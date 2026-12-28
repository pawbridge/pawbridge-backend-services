import logging
import threading
from functools import lru_cache

from fastapi import HTTPException, status

from app.chatbot.health.answer import (
    FALLBACK_ANSWER,
    build_evidence,
    check_answer,
    check_plain_answer,
    health_cards,
    sources_for,
    strip_citations,
)
from app.chatbot.health.knowledge import entries_version, load_entries
from app.chatbot.health.notes import health_notes
from app.chatbot.health.retriever import HealthMatch, RuleHealthRetriever
from app.chatbot.prompt_builder import INTERNAL_MARKERS, PLAIN_SECTION_MARKERS, build_general_prompt, build_prompt
from app.chatbot.provider import (
    ChatbotProviderConfigurationError,
    ChatbotProviderTruncatedError,
    ChatbotProviderUpstreamError,
    get_chatbot_provider,
)
from app.chatbot.tracing import CHAIN, INPUT, OUTPUT, RETRIEVER, record, record_documents, trace_id, traced
from app.settings import ChatbotSettings

SAFETY_NOTICE = (
    "이 답변은 일반적인 참고 정보이며, 정확한 건강 상태나 치료 판단은 "
    "동물병원 또는 수의사에게 확인해 주세요."
)

# uvicorn 로그와 같은 출력으로 나가야 운영 로그(Loki)에 모인다(gemini_provider와 같은 로거).
logger = logging.getLogger("uvicorn.error")


@lru_cache(maxsize=1)
def health_retriever() -> RuleHealthRetriever:
    """승인된 해설로 규칙 검색기를 한 번만 만든다. HEALTH_RAG_DISABLED_IDS의 해설은 뺀다.

    고정 흐름과 에이전트 도구가 모두 이 검색기를 쓰므로, 뺀 해설은 근거, 출처, 카드 어디에도 나오지 않는다.
    해설이 잘못됐거나, 끄라는 id가 승인된 해설에 없거나(오타), 남는 해설이 없으면 실패한다.
    """
    entries = approved_entries()
    logger.info("Health RAG entries: loaded=%d disabled=%s", len(entries), ",".join(sorted(ChatbotSettings.load().disabled_health_entry_ids())) or "-")
    return RuleHealthRetriever(entries)


def approved_entries() -> list:
    """승인된 해설에서 HEALTH_RAG_DISABLED_IDS를 뺀 목록. 오타 id나 빈 목록이면 실패한다."""
    entries = load_entries()
    disabled = ChatbotSettings.load().disabled_health_entry_ids()
    unknown = sorted(disabled - {entry.id for entry in entries})
    if unknown:
        raise RuntimeError(f"HEALTH_RAG_DISABLED_IDS에 승인된 해설에 없는 id가 있습니다: {', '.join(unknown)}")
    entries = [entry for entry in entries if entry.id not in disabled]
    if not entries:
        raise RuntimeError("HEALTH_RAG_ENABLED인데 쓸 수 있는 승인된 건강 해설이 하나도 없습니다")
    return entries


from app.chatbot.health.retriever import MAX_RESULTS, HealthMatch  # noqa: E402


class SafeHybridRetriever:
    """하이브리드 검색. 임베딩 서비스가 실패하면 그 질문은 규칙 검색만으로 답한다(상담 전체를 실패시키지 않는다)."""

    def __init__(self, rule: RuleHealthRetriever, hybrid):
        self._rule = rule
        self._hybrid = hybrid

    def search(self, notice_text, question, species):
        try:
            return self._hybrid.search(notice_text, question, species)
        except Exception as exc:  # noqa: BLE001 - 임베딩 서비스 장애는 종류와 관계없이 규칙 검색으로 돌린다
            logger.warning("Health hybrid search failed: error=%s", type(exc).__name__)
            return self._rule.search(notice_text, question, species)

    def blocked_entry_ids(self, notice_text, question, species):
        return self._rule.blocked_entry_ids(notice_text, question, species)

    def diseases_negative_in_notice(self, notice_text, query, species):
        return self._rule.diseases_negative_in_notice(notice_text, query, species)

    def search_tool(self, notice_text, query, original_question, species):
        """에이전트 검색 도구용 하이브리드. 규칙은 모델이 바꾼 검색어로 찾고, 벡터는 두 질의가 합의한 해설만 더한다.

        - 벡터로 더하는 해설은 많아야 하나다: 모델이 바꾼 검색어의 벡터 1위가 원래 질문의 벡터 상위 VECTOR_TOP_K 안에 있고
          원래 질문 기준 기준값을 넘을 때만. 11/11 로컬 실측에서 원래 질문만의 1위는 자주 틀렸고("앞이 안 보인다고"의
          1위 예후불량, 실명은 3위), 두 질의 상위 3개의 교집합도 3위 자리에 잡음이 남았다("털이 빠지고 긁어요"의 탈수).
        - 기준값과 범위 밖 관문은 원래 질문에만 건다(11/06~07에 질문 문장으로 고른 값이다).
        - 규칙이 공고의 "없음, 음성, 예방, 접종" 문맥으로 해설을 하나라도 막은 질문에는 벡터를 쓰지 않는다
          (예: "외부기생충 예방 도포 완료" 공고의 "피부는 괜찮나요?", "외상 없음" 공고의 "다친 데 없나요?").
        """
        results = list(self._rule.search(notice_text, query, species))
        if not original_question or len(results) >= MAX_RESULTS:
            return results[:MAX_RESULTS]
        blocked = self._rule.blocked_entry_ids(notice_text, original_question, species) | self._rule.blocked_entry_ids(
            notice_text, query, species
        )
        if blocked:
            return results
        if self._names_entry_only_for_other_species(original_question, query, species):
            return results
        try:
            vector = self._hybrid_vector()
            if vector is None:
                return results
            if vector.is_off_topic(original_question):
                return results
            if not query:
                return results
            by_question = {entry.id: score for entry, score in vector.scores(original_question, species)[:VECTOR_TOP_K]}
            query_top = vector.scores(query, species)[:1]
        except Exception as exc:  # noqa: BLE001 - 임베딩 서비스 장애는 종류와 관계없이 규칙 검색으로 돌린다
            logger.warning("Health hybrid search failed: error=%s", type(exc).__name__)
            return results
        if not query_top:
            return results
        entry = query_top[0][0]
        score = by_question.get(entry.id)
        if score is None or score < VECTOR_THRESHOLD or entry.id in {match.entry.id for match in results}:
            return results
        results.append(HealthMatch(entry, score, "vector-agreed", basis="question"))
        return results

    def _hybrid_vector(self):
        return self._hybrid._vector

    def _names_entry_only_for_other_species(self, original_question, query, species) -> bool:
        """질문이나 검색어에 해설의 병명이 있는데 그 해설이 이 종에는 없는지 본다.

        이때 벡터는 가장 가까운 다른 해설을 붙인다. 11/17 실제 Claude 비교에서 고양이의 "슬개골 탈구 있나요?"
        (슬개골 해설은 개 전용)에 탈장 해설이 붙었다. 해설이 없다는 답이 맞으므로 벡터를 쓰지 않는다.
        """
        if not species:
            return False
        for text in (original_question, query):
            any_species = {match.entry.id for match in self._rule.search(None, text, None)}
            if any_species - {match.entry.id for match in self._rule.search(None, text, species)}:
                return True
        return False


class BackgroundVectorIndex:
    """기동 때 임베딩 서비스에 닿지 못했을 때 쓰는 하이브리드 자리. 뒤에서 색인을 다시 만들고, 그 전까지는 규칙만 쓴다.

    Mac을 다시 켜면 Docker의 python-api가 launchd 임베딩 서비스보다 먼저 뜰 수 있다. 예전에는 그때 규칙 검색으로
    시작한 뒤 python-api를 다시 만들 때까지 벡터를 쓰지 않았다.
    """

    def __init__(self, rule: RuleHealthRetriever, build_vector, retry_seconds: float):
        self._rule = rule
        self._build_vector = build_vector
        self._retry_seconds = retry_seconds
        self._vector = None
        self._stop = threading.Event()
        self._thread = threading.Thread(target=self._retry, name="health-vector-index", daemon=True)
        self._thread.start()

    def _retry(self):
        while not self._stop.wait(self._retry_seconds):
            try:
                vector = self._build_vector()
            except Exception as exc:  # noqa: BLE001 - 다음 주기에 다시 시도한다
                logger.warning("Health hybrid search still unavailable: error=%s", type(exc).__name__)
                continue
            self._vector = vector
            logger.info("Health hybrid search ready after retry: threshold=%s margin=%s", VECTOR_THRESHOLD, OFF_TOPIC_MARGIN)
            return

    def search(self, notice_text, question, species):
        vector = self._vector
        if vector is None:
            return self._rule.search(notice_text, question, species)
        from app.chatbot.health.vector import HybridHealthRetriever

        return HybridHealthRetriever(self._rule, vector).search(notice_text, question, species)


@lru_cache(maxsize=1)
def agent_health_retriever():
    """에이전트 검색 도구가 쓰는 검색기. EMBEDDING_SERVICE_URL이 있으면 규칙 + 벡터 하이브리드, 없으면 규칙만.

    코드의 첫 검색(고정 흐름과 같은 단계)은 계속 규칙만 쓴다(11/09 결정: 하이브리드는 에이전트 도구에 붙인다).
    기준값과 관문 여유는 11/06~07 한국어 보류 세트에서 고른 값이다(bge-m3, split 0.475, 관문 +0.10).
    """
    rule = health_retriever()
    settings = ChatbotSettings.load()
    if not settings.embedding_service_url:
        return rule
    from pathlib import Path

    from app.chatbot.health.remote_embedder import RemoteEmbedder
    from app.chatbot.health.vector import HybridHealthRetriever, VectorHealthRetriever

    examples_path = Path(__file__).parent / "health" / "off_topic_examples.txt"
    examples = [line.strip() for line in examples_path.read_text(encoding="utf-8").splitlines() if line.strip()]

    def build_vector():
        return VectorHealthRetriever(
            approved_entries(),
            RemoteEmbedder(settings.embedding_service_url),
            mode="split",
            threshold=VECTOR_THRESHOLD,
            off_topic_examples=examples,
            off_topic_margin=OFF_TOPIC_MARGIN,
        )

    try:
        vector = build_vector()
    except Exception as exc:  # noqa: BLE001 - 임베딩 서비스가 없으면 규칙 검색으로 시작하고 뒤에서 다시 붙인다
        logger.warning("Health hybrid search unavailable at startup: error=%s", type(exc).__name__)
        return SafeHybridRetriever(rule, BackgroundVectorIndex(rule, build_vector, VECTOR_INDEX_RETRY_SECONDS))
    logger.info("Health hybrid search ready: threshold=%s margin=%s", VECTOR_THRESHOLD, OFF_TOPIC_MARGIN)
    return SafeHybridRetriever(rule, HybridHealthRetriever(rule, vector))


VECTOR_THRESHOLD = 0.475
# 두 질의(원래 질문, 모델이 바꾼 검색어)의 벡터 상위 몇 개끼리 겹쳐 보는지.
VECTOR_TOP_K = 3
OFF_TOPIC_MARGIN = 0.10
# 기동 때 임베딩 서비스에 닿지 못하면 이 간격으로 색인을 다시 만든다(서비스 기동은 가중치 읽기 포함 약 10초).
VECTOR_INDEX_RETRY_SECONDS = 30.0


@lru_cache(maxsize=1)
def health_knowledge_version() -> str:
    return entries_version()


def log_health_answer(
    matches: list[HealthMatch], used: list[int], fallback: bool, problems: list[str] | None = None
) -> None:
    """어떤 해설을 찾았고 그중 몇 번 근거를 썼는지 남긴다. 질문과 답 내용은 대화 기록에 있으므로 넣지 않는다.

    trace는 이 질문의 추적 기록 번호다(추적이 꺼져 있으면 "-"). 기존 칸 순서를 바꾸지 않으려고 맨 앞에 둔다.
    대체 답변으로 바꿨으면 이유(어느 검사에 걸렸는지)도 남긴다. 이유가 없던 때는 답이 왜 바뀌었는지
    로그로 알 수 없었다(11/29 "감기약 먹여도 돼요?" 질문). 이유는 검사 이름과 규칙이고 답 문장은 들어가지 않는다.
    """
    reason = " / ".join(problems or []) if fallback else ""
    # 검사 결과를 지금 열려 있는 기록(에이전트는 답 검사, 고정 흐름은 요청)에도 적는다.
    record(**{"chatbot.check.fallback": fallback, "chatbot.check.problems": problems or [], "chatbot.check.used": used})
    logger.info(
        "Health RAG answer: trace=%s entries=%s used=%s fallback=%s knowledge=%s reason=%s",
        trace_id(),
        ",".join(f"{match.entry.id}:{match.basis}" for match in matches) or "-",
        ",".join(str(number) for number in used) or "-",
        str(fallback).lower(),
        health_knowledge_version(),
        reason or "-",
    )


def load_health_retriever_if_enabled() -> None:
    """기동 때 부른다. 설정이 켜져 있으면 해설을 미리 읽어 잘못된 상태를 요청 전에 드러낸다.

    에이전트 모드면 그래프와 모델도 미리 만든다. 설정이 잘못됐으면(agent인데 해설 RAG 꺼짐, 키 없음,
    에이전트를 지원하지 않는 제공자) 여기서 멈춘다.
    """
    settings = ChatbotSettings.load()
    if settings.health_rag_enabled:
        health_retriever()
    if settings.chatbot_mode == "agent":
        from app.chatbot.agent.graph import agent_graph
        from app.chatbot.agent.models import chat_model, fallback_chat_model, fallback_provider_name

        agent_graph()
        agent_graph(include_similar=False)
        chat_model()
        # 예비 제공자를 적었는데 키가 없으면 장애 때에야 드러나므로 기동에서 멈춘다.
        if fallback_provider_name():
            fallback_chat_model()
            get_chatbot_provider(fallback_provider_name())
        # 하이브리드 색인(해설 조각 벡터)을 첫 질문 전에 만든다. 임베딩 서비스가 없으면 규칙만으로 시작한다.
        agent_health_retriever()


@traced("find_health_evidence", RETRIEVER)
def find_health_evidence(animal, question: str) -> tuple[list[HealthMatch], list]:
    """공고 특이사항과 질문으로 해설을 찾고 번호 붙은 근거로 묶는다."""
    matches = health_retriever().search(animal.specialMark, question, animal.species)
    record(**{INPUT: question, "chatbot.notice.special_mark": animal.specialMark})
    record_documents((match.entry.id, f"{match.entry.title} ({match.basis}: {match.reason})", match.score) for match in matches)
    return matches, build_evidence(matches, animal.species)


# 답에 도구 이름이나 프롬프트 칸 이름이 나왔을 때 대신 보내는 답. 대개 "무엇을 할 수 있냐"는 질문에서 생긴다.
INTERNALS_FALLBACK = (
    "이 아이의 건강 상태 설명, 입양 자격과 절차, 비용 지원 안내, 생김새가 비슷한 다른 아이 찾기를 도와드릴 수 있어요. "
    "궁금한 점을 물어봐 주세요."
)


def find_health_notes(notice: str | None, species: str | None) -> list[dict]:
    """공고에 적힌 건강 표현과 풀이. 건강 해설이 꺼져 있으면 빈 목록이다."""
    if not ChatbotSettings.load().health_rag_enabled:
        return []
    return health_notes(health_retriever(), notice, species)


def leaked_internals(answer: str) -> list[str]:
    lowered = answer.lower()
    return [marker for marker in INTERNAL_MARKERS if marker.lower() in lowered]


def without_section_brackets(answer: str) -> str:
    """PLAIN_SECTION_MARKERS의 괄호만 뺀다("[보호소 정보]에 따르면" → "보호소 정보에 따르면")."""
    for marker in PLAIN_SECTION_MARKERS:
        answer = answer.replace(marker, marker[1:-1])
    return answer


# 공고 없이 묻는 질문(메인 화면)에서 내부 표기가 나왔을 때 대신 보내는 답. "이 아이"가 없는 화면이라 따로 둔다.
GENERAL_INTERNALS_FALLBACK = (
    "보호동물 입양 절차와 자격, 입양비 지원, 데려오기 전 준비와 데려온 뒤 적응, 건강 정보 안내를 도와드릴 수 있어요. "
    "궁금한 점을 물어봐 주세요."
)


def chatbot_response(
    provider_name: str, answer: str, sources: list, cards: list, internals_fallback: str | None = None
) -> dict:
    """모든 답이 나가는 출구. 프롬프트 규칙을 모델이 어겨도 내부 표기가 화면에 나가지 않게 여기서 막는다.

    괄호만 빼면 평범한 말이 되는 칸 이름(PLAIN_SECTION_MARKERS)만 나온 답은 괄호를 빼고 그대로 보낸다.
    도구 이름이나 다른 칸 이름이 하나라도 있으면 답 전체를 바꾼다.
    """
    leaked = leaked_internals(answer)
    if leaked and all(marker in PLAIN_SECTION_MARKERS for marker in leaked):
        cleaned = without_section_brackets(answer)
        # 괄호를 뺀 뒤에도 표기가 남으면("[[보호소 정보]]"처럼 겹친 경우) 아래에서 답 전체를 바꾼다.
        if not leaked_internals(cleaned):
            logger.info("Chatbot answer kept: section brackets removed=%s", ",".join(leaked))
            answer = cleaned
            leaked = []
    if leaked:
        # 답 내용은 남기지 않는다(질문과 답을 기록하지 않는다). 어떤 표기였는지만 남긴다.
        logger.warning("Chatbot answer replaced: internal markers=%s", ",".join(leaked))
        answer = internals_fallback or INTERNALS_FALLBACK
        sources = []
    return {
        "answer": answer,
        "safetyNotice": SAFETY_NOTICE,
        "provider": provider_name,
        "sources": sources,
        "healthCards": cards,
    }


async def answer_fixed(provider, req, matches, evidence, timeout: float | None = None) -> dict:
    """고정 흐름: 모델을 한 번 불러 답하고 검사한다. 에이전트가 실패했을 때의 비상 경로로도 쓴다.

    evidence가 None이면 건강 해설 RAG를 끈 기존 동작, 빈 목록이면 켰지만 근거를 못 찾은 경우다.
    """
    animal = req.animalContext
    try:
        prompt = build_prompt(animal, req.recentMessages, req.question, evidence)
        answer = await provider.generate_answer(prompt, json_output=bool(evidence), timeout=timeout)
    except ChatbotProviderConfigurationError as exc:
        raise HTTPException(
            status_code=status.HTTP_500_INTERNAL_SERVER_ERROR,
            detail=str(exc),
        ) from exc
    except ChatbotProviderTruncatedError as exc:
        # 근거 답변이 잘렸으면 오류 대신 대체 답변을 보낸다.
        if not evidence:
            raise HTTPException(status_code=status.HTTP_502_BAD_GATEWAY, detail=str(exc)) from exc
        cards = health_cards(matches, animal.species)
        log_health_answer(matches, [], True, ["응답이 잘림"])
        return chatbot_response(provider.name, strip_citations(FALLBACK_ANSWER), [], cards)
    except ChatbotProviderUpstreamError as exc:
        raise HTTPException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            detail=str(exc),
        ) from exc

    sources = []
    cards = []
    if evidence:
        checked = check_answer(answer, evidence, expect_json=True)
        sources = sources_for(checked.used, evidence)
        cards = health_cards(matches, animal.species)
        log_health_answer(matches, checked.used, checked.fallback, checked.problems)
        answer = strip_citations(checked.answer)
    elif evidence is not None:
        # 설정은 켜졌지만 근거를 찾지 못한 답도 의학 표현을 검사한다.
        plain = check_plain_answer(answer)
        answer = plain.answer
        log_health_answer([], [], plain.fallback, plain.problems)

    return chatbot_response(provider.name, answer, sources, cards)


async def answer_general(provider, req, timeout: float | None = None) -> dict:
    """특정 공고 없이 묻는 질문(메인 화면)의 고정 흐름. 모델을 한 번 불러 일반 안내로 답하고 의학 표현을 검사한다.

    에이전트 모드에서는 공고 없는 질문도 에이전트가 답하고(agent.service.create_agent_message), 이 함수는
    고정 흐름 모드(CHATBOT_MODE=rag)와 에이전트가 멈췄을 때의 비상 경로로만 쓴다.
    """
    try:
        prompt = build_general_prompt(req.recentMessages, req.question)
        answer = await provider.generate_answer(prompt, json_output=False, timeout=timeout)
    except ChatbotProviderConfigurationError as exc:
        raise HTTPException(status_code=status.HTTP_500_INTERNAL_SERVER_ERROR, detail=str(exc)) from exc
    except (ChatbotProviderTruncatedError, ChatbotProviderUpstreamError) as exc:
        raise HTTPException(status_code=status.HTTP_502_BAD_GATEWAY, detail=str(exc)) from exc
    plain = check_plain_answer(answer)
    record(**{"chatbot.check.fallback": plain.fallback, "chatbot.check.problems": plain.problems})
    logger.info("Chatbot general answer: fallback=%s reason=%s", str(plain.fallback).lower(), " / ".join(plain.problems))
    return chatbot_response(provider.name, plain.answer, [], [], GENERAL_INTERNALS_FALLBACK)


def provider_or_500():
    try:
        return get_chatbot_provider()
    except ChatbotProviderConfigurationError as exc:
        raise HTTPException(status_code=status.HTTP_500_INTERNAL_SERVER_ERROR, detail=str(exc)) from exc


class ChatbotService:
    @traced("chatbot.request", CHAIN)
    async def create_message(self, req):
        settings = ChatbotSettings.load()
        record(**{
            INPUT: req.question,
            "chatbot.mode": settings.chatbot_mode,
            "chatbot.general": req.animalContext is None,
            "chatbot.animal_id": req.animalId,
            "chatbot.recent_messages": len(req.recentMessages),
        })
        response = await self._answer(req, settings)
        record(**{OUTPUT: response["answer"], "chatbot.answer.provider": response["provider"]})
        return response

    async def _answer(self, req, settings):
        # 에이전트 모드에서는 공고가 있든 없든 같은 상담 에이전트가 답한다(공고 없으면 공고 칸과 비슷한 동물 도구만 빠진다).
        if settings.chatbot_mode == "agent":
            # 에이전트 모드에서만 LangChain을 불러 고정 흐름의 기동 메모리를 늘리지 않는다.
            from app.chatbot.agent.service import create_agent_message

            return await create_agent_message(req)
        if req.animalContext is None:
            return await answer_general(provider_or_500(), req)

        matches = []
        evidence = None
        if settings.health_rag_enabled:
            matches, evidence = find_health_evidence(req.animalContext, req.question)
        return await answer_fixed(provider_or_500(), req, matches, evidence)
