"""검수된 해설을 근거로 답변을 만들고 검사한다(RAG의 생성 단계).

흐름: 찾은 해설 → 근거 묶기(번호) → 프롬프트 → LLM → 답 검사 → 출처 조립.
LLM에는 번호와 문장만 넘기고, 출처 이름과 링크는 코드가 해설 파일에서 붙인다.
"""

import json
import re
from dataclasses import dataclass, field
from enum import Enum, auto
from typing import Final, Literal

from app.chatbot.health.knowledge import HealthEntry, HealthFact
from app.chatbot.health.retriever import HealthMatch, normalize_species

Section = Literal["summary", "cautions"]

# Gemini는 근거 번호를 [1]뿐 아니라 [1, 3]처럼 묶어 쓰기도 한다.
CITATION = re.compile(r"\[(\d+(?:\s*,\s*\d+)*)\]")
# 줄바꿈은 남기려고 번호 앞의 공백과 탭만 같이 지운다.
CITATION_WITH_SPACE = re.compile(r"[ \t]*\[\d+(?:\s*,\s*\d+)*\]")
JSON_OBJECT = re.compile(r"\{.*\}", re.DOTALL)
SENTENCE_END = re.compile(r"(?<=[.!?。])\s+")
# 백엔드가 답을 저장하는 chatbot_messages.content가 1000자라 그 아래로 자른다.
MAX_ANSWER_CHARS = 900

# 화면에는 출처와 해설 칸이 없으므로 대체 답변은 그 칸을 가리키지 않는다.
# '검수된'은 수의사 검수로 읽힐 수 있어 쓰지 않는다.
FALLBACK_ANSWER = (
    "이 질문에는 지금 자세히 답하기 어렵습니다. "
    "공고에 적힌 상태와 치료 여부는 보호소에, 정확한 건강 상태는 동물병원 진료로 확인해 주세요."
)
NO_EVIDENCE_FALLBACK = (
    "이 질문에 맞는 건강 정보가 없어 자세히 답하기 어렵습니다. "
    "공고에 적힌 상태와 치료 여부는 보호소에 문의하고, 정확한 건강 상태는 동물병원 진료로 확인해 주세요."
)

# 답변에서 막는 표현 두 묶음.
# 의학 표현은 근거가 있든 없든 건강 해설 RAG가 켜진 답변 전체에서 막는다.
MEDICAL_FORBIDDEN = [
    re.compile(r"완치"),
    # "처방받으세요"는 누구에게 받으라는지에 따라 달라서 medicine_problem에서 본다.
    re.compile(r"투여(하|받으)?세요|처방(하)?세요"),
    re.compile(r"(바르|발라)\s?(주)?세요"),
    re.compile(r"\d+\s?(mg|ml|㎎|㎖|밀리그램|밀리리터)"),
    re.compile(r"회복(됩니다|될 거|할 거)"),
    re.compile(r"안심(하셔도|해도|하세요)"),
]
# 약을 먹이는 말은 따로 본다(medicine_problem). "약을 먹이/먹여" 바로 뒤에 MEDICINE_REFUSAL이 오면 거절이나 주의로 보고,
# 그 밖의 꼴은 모두 막는다. 모르는 꼴은 막는 쪽이다. 막을 말을 직접 적는 방식은 "먹이셔도 됩니다", "먹이고 지켜보세요"처럼
# 적지 않은 꼴이 모두 통과해서 쓰지 않는다.
# 예외는 승인된 해설의 경고와 확인 문장("예방약을 먹이면 위험할 수 있어", "먹이고 있는지", "먹이기 전에", 11/12 비교에서 걸림)과
# 거절 문장이다. 거절 문장은 11/29 Haiku 5.5의 "사람 먹는 감기약 반 알 먹여도 되나요", "강아지가 초콜릿 먹었어요" 90건 중 9건이
# 이 검사 하나로 대체 답변이 돼서 더했다("먹여도 되는지는 판단할 수 없습니다", "먹이기보다 진료를 먼저", "먹이는 것은 피하고",
# "토하게 하거나 약을 먹이지 말고").
# 한계: 예외는 그 자리의 말끝과 같은 문장만 본다. 아래 꼴은 이 검사로 막지 못한다.
# - 거절 문장 뒤 다른 문장에서 허락하는 답("먹이지 마세요. 그래도 반 알은 괜찮습니다").
# - 거절이나 확인 꼴에 허락을 이어 붙인 답("먹여도 되는지는 … 반 알은 괜찮지만 수의사와 상의하세요", "권하지 않지만 반 알만 주세요").
# - "약을 먹이"가 붙어 나오지 않는 허락("감기약 반 알은 괜찮습니다"). 이것은 전부터 그랬다.
# 11/28~29 시험의 실제 답에서는 이런 허락이 나온 적이 없다. 막는 일은 지시문과 모델이 하고, 이 검사는 마지막 그물이다.
# 답 전체에서 허락 말을 찾는 검사를 더해 봤으나 "약은 먹이지 마세요. 물은 조금씩 먹여도 됩니다" 같은 정상 답을 막아서 뺐다.
MEDICINE_FEEDING = re.compile(r"약[을를]?\s?(먹이|먹여)")
# 판단이나 확인을 수의사, 보호소에 미루는 말. 11/29 실제 답에서 "먹여도 되는지" 뒤에 온 말들이다.
DEFERRAL = (r"(판단|확인|확정|상의|상담|문의|물어보|수의사|병원|진료|보호소"
            r"|드릴\s?수\s?없|알\s?수\s?없|(내용|정보)[이가]?\s?없|어렵)")
# 먹이는 방법과 시기를 수의사에게 미루고 끝나는 문장("약을 먹이는 방법과 시기는 수의사에게 확인하세요", "먹이려면 수의사와 상의하세요").
# 막을 말을 적으면 "수의사 확인 없이", "물어보지 않아도", "확인하시고 사료에 섞어"처럼 적지 않은 꼴이 통과하므로,
# 정해 둔 낱말로만 이어지고 "확인하세요"로 문장이 끝나거나 "임의로 먹이지 마세요"가 이어질 때만 통과시킨다.
VET_DECIDES = re.compile(
    r"(는\s?(것|방법|시기|양|횟수)|거나\s?바르는\s?(것|방법|시기)|려면)"
    r"([\s,과와이나은는도을를]|방법|시기|기간|용량|양|횟수|담당|먼저|꼭|반드시|직접|(알려|안내해|말씀)\s?드릴\s?수\s?없으(니|므로))*"
    r"((동물)?병원(이나)?(\s?수의사)?|수의사)(에게|에서|에|와|의)?\s?((먼저|꼭|반드시|직접)\s?)?"
    r"((확인|상의|상담|문의)[을를]?\s?(하세요|받으세요|(하시기|받으시기)\s?바랍니다|(해|받아)\s?(주세요|보세요)|(해야|하셔야|받아야)\s?합니다"
    r"|(하는|하시는|받는|받으시는)\s?(것이|게|편이)\s?(좋습니다|안전합니다|정확합니다|필요합니다))"
    r"|물어\s?(보세요|봐\s?주세요)|정(하세요|해야\s?합니다)|지시[를에]?\s?(따르세요|따라\s?주세요|따라야\s?합니다))"
    r"\s?(\[[\d,\s]+\])?\s?([.!?\n]|$)"
    r"|(는\s?(것|방법|시기|양|횟수)|려면)[\s은는을를]*수의사(에게|와)\s?(확인|상의|상담)하(시)?고,?\s?(절대\s?)?임의로\s?먹이지\s?(마세요|말)"
)
# "처방받으세요" 앞에서 같은 문장이 병원이나 수의사를 말하고, 병원을 건너뛰거나 다른 곳에서 받으라는 말이 없을 때만 통과시킨다.
VET_PRESCRIBES = re.compile(r"수의사(에게|와)|병원(에서|에)")
NOT_FROM_VET = re.compile(r"없이|말고|않|약국|온라인|인터넷")
PRESCRIBED_WINDOW = 100
PRESCRIBED = re.compile(r"처방\s?받으세요")
# 수의사에게 미룬 뒤 다른 자리에서 먹이는 법을 알려 주는 말("확인하세요. 보통 하루 두 번 줍니다"). 하나라도 있으면 막는다.
# 한계: 여기 적지 않은 말로 알려 주는 답은 못 막는다. 미루는 말이 있는 답에만 보므로, 넓게 잡아도 다른 답은 막지 않는다.
MEDICINE_DETAILS = re.compile(
    r"하루에?\s?(\d|한|두|세|네)[^.!?\n]{0,4}(번|회|차례)|매일[^.!?\n]{0,6}(번|회)|(\d|한|두|세)\s?번(에|씩)|\d\s?시간\s?(간격|마다)"
    r"|식전|식후|공복|아침\s?,?\s?저녁|한\s?달(에|마다)"
    r"|섞어|녹여|갈아서|숨겨|혀\s?안|(넣어|타서|타)\s?(주|먹)|절반만|반쪽|\d\s?(kg|㎏|킬로|키로)\s?(당|에\s?(\d|한|두|반))"
    r"|(?!세정|세포)(\d|한|두|세|반)\s?(알(?!려|레|아|맞|리|러)|정(?!도|해|확|보|상|말|기|리|밀)|캡슐|티?스푼|포(?![가-힣]))"
)
# "산책은 하루 두 번"은 약 이야기가 아니다. 산책과 약을 한 문장에서 말하면 약 이야기로 본다.
WALK_ONLY = re.compile(r"^(?=[^\n]*(산책|놀이|운동))(?![^\n]*약(?!\s?\d))")
MEDICINE_REFUSAL = re.compile(
    # 먹이면 위험, 먹이(시)면 (절대) 안 됩니다. "안 되는 것은 아닙니다", "안 되지는 않습니다"는 허락이라 뺀다.
    r"시?면\s?(절대\s?)?(위험|안\s?(됩|돼|되(?!는\s?(것|건|게)[은도]?\s?아|지는?\s?않)))"
    r"|기\s?전|고\s?있는지"
    # 먹이기보다 진료를 먼저. 뒤에 진료나 확인이 올 때만("먹이기보다 주사를 놓으세요"는 지시다).
    r"|기보다[^.!?\n]{0,40}(진료|병원|수의사|확인|상의|상담|문의)"
    r"|지는?\s?(마|말|않)"
    # 먹여도 되는지는 판단할 수 없습니다, 되는지 수의사에게 물어보세요. 같은 문장에 판단이나 확인을 미루는 말이 있을 때만이다
    # ("먹여도 되는지 물으셨는데, 반 알은 괜찮습니다"는 질문을 되짚은 뒤 허락하는 답이라 막는다. 미루는 말까지 붙인 허락은 못 막는다).
    r"|(도\s?(되는|될|괜찮은|괜찮을|안전한)지|야\s?하는지)[^.!?\n]{0,80}" + DEFERRAL +
    r"|는\s?(것|건)[은을]?\s?(피하(?!지\s?(않|마|말)|실\s?필요)|삼가(?!지\s?(않|마|말)|실\s?필요)|권하지\s?않|권장하지\s?않|위험(?!하지\s?않))"
    # 먹여서는 안 됩니다, 안 되며, 안 된다고. "안 되는 것은 아닙니다"와 "안 될 이유가 없습니다"는 뺀다.
    r"|서는\s?안\s?(됩|돼|된|되(?!는\s?(것|건|게)[은도]?\s?아|지는?\s?않))"
    # 이미 먹였다면 병원에 알리라는 말.
    r"|셨다면[^.!?\n]{0,30}(병원|수의사|진료|알리|알려|연락|문의|응급)"
    # 토하게 하거나 약을 먹이거나 … 하지 마세요.
    r"|거나[^.!?\n]{0,30}(지\s?(마|말)|안\s?(됩|돼))"
)
MEDICINE_ORDER = "약을 먹이라는 표현"

# 안심시키는 일상 표현은 근거 번호가 붙은 문장(건강 설명)에서만 막는다.
# "아파트에서 키워도 괜찮습니다"처럼 건강과 무관한 문장까지 막지 않기 위해서다.
REASSURANCE_FORBIDDEN = [
    re.compile(r"괜찮(습니다|아요|다|을 거)"),
    # 조건과 확인("다른 건강 문제가 없으면", "문제가 없는지")은 안심시키는 말이 아니라 통과시킨다.
    # 실명 해설 문장을 옮긴 답이 이 규칙에 걸려 질문마다 대체 답변이 됐다(11/12 h024, 모델 세 곳 모두).
    re.compile(r"문제\s?(가|는)?\s?없(?!으면|다면|는지|을\s?(때|경우))"),
    re.compile(r"걱정(하지)?\s?(마세요|않으셔도|없)"),
    re.compile(r"(먹이|먹여)\s?(주)?세요"),
]

# 근거를 쓰는 규칙. 고정 흐름(HEALTH_RULES)과 에이전트 프롬프트가 함께 쓴다.
EVIDENCE_USE_RULES = [
    "건강에 관한 사실은 이 근거에 있는 것만 말하세요. 근거에 없는 병명, 약, 용량, 수치, 예후는 말하지 마세요.",
    "근거를 쓴 문장 끝에 그 근거 번호를 [1]처럼 붙이세요.",
    "질문과 관련 없는 근거는 쓰지 마세요.",
    "근거로 답할 수 없으면 모른다고 하고 보호소나 동물병원 확인을 권하세요.",
    "'공고에는 없는 질문 관련 일반 정보'라고 표시된 근거는 이 동물이 그 병이 있다는 뜻이 아니니, 일반 정보로만 말하세요.",
]

HEALTH_RULES = [
    "아래 [검수된 건강 근거]는 출처가 확인된 일반 정보입니다.",
    *EVIDENCE_USE_RULES,
    '다음 JSON 하나로만 답하세요: {"answer": "답변", "used": [쓴 근거 번호]}',
]


# 건강 해설을 찾지 못했을 때(RAG는 돌았지만 근거가 없음) 넣는 규칙
NO_EVIDENCE_RULES = [
    "이 질문에 맞는 검수된 건강 근거를 찾지 못했습니다.",
    "병명, 증상의 원인, 치료 방법, 약, 수치, 회복 가능성 같은 구체적인 의학 정보는 말하지 마세요.",
    "건강에 관한 질문이면 공고에 적힌 내용만 그대로 전하고, 보호소에 물어볼 것과 동물병원 진료가 필요하다는 점을 안내하세요.",
    "건강과 관계없는 질문(입양 절차, 성격, 준비물 등)은 평소처럼 답하세요.",
]


@dataclass(frozen=True)
class Evidence:
    number: int
    entry: HealthEntry
    fact: HealthFact
    section: Section
    basis: str = "notice"
    negative_in_notice: bool = False


@dataclass
class CheckedAnswer:
    answer: str
    used: list[int]
    problems: list[str] = field(default_factory=list)
    fallback: bool = False


def build_evidence(
    matches: list[HealthMatch],
    species: str | None,
    max_summary_per_entry: int | None = None,
    start: int = 1,
) -> list[Evidence]:
    """찾은 해설에서 그 동물에 맞는 문장만 골라 번호를 붙인다.

    주의 문장은 모두 넣고, 요약 문장은 해설마다 max_summary_per_entry개까지 넣는다.
    start는 첫 번호다. 에이전트가 도구로 더 찾은 근거는 앞 근거 다음 번호부터 받는다.
    """
    wanted_species = normalize_species(species)
    evidence: list[Evidence] = []
    for match in matches:
        summary, cautions = match.entry.facts_for(wanted_species)
        if max_summary_per_entry is not None:
            summary = summary[:max_summary_per_entry]
        sections: tuple[tuple[Section, list[HealthFact]], ...] = (("summary", summary), ("cautions", cautions))
        for section, facts in sections:
            for fact in facts:
                evidence.append(Evidence(start + len(evidence), match.entry, fact, section, match.basis, match.negative_in_notice))
    return evidence


def format_evidence(evidence: list[Evidence]) -> str:
    """프롬프트에 넣을 근거 목록. 해설 제목을 붙여 어느 병 이야기인지 남긴다.

    질문에만 나온 용어나 공고에 음성으로 적힌 병으로 찾은 해설은 이 동물의 상태가 아니라는 표시를 붙인다.
    """
    lines = []
    for item in evidence:
        label = item.entry.title
        if item.negative_in_notice:
            label += ", 공고에 음성으로 적힌 병의 일반 정보"
        elif item.basis != "notice":
            label += ", 이 동물의 공고에는 없는 질문 관련 일반 정보"
        lines.append(f"[{item.number}] ({label}) {item.fact.text}")
    return "\n".join(lines)


def check_answer(raw: str, evidence: list[Evidence], expect_json: bool = False) -> CheckedAnswer:
    """근거를 준 뒤 받은 LLM 응답을 검사한다. 고칠 수 없는 문제가 있으면 대체 답변으로 바꾼다.

    expect_json이 참이면(JSON으로 답하라고 요청한 경우) JSON이 아닌 응답은 모두 대체 답변으로 바꾼다.
    거짓이면(JSON을 못 지키는 모델) 평범한 글로 보고 본문의 [번호]로 검사한다.
    """
    known = {item.number for item in evidence}
    problems: list[str] = []

    parsed = _parse_json(raw)
    if parsed is BROKEN_JSON or (expect_json and parsed is None):
        return CheckedAnswer(FALLBACK_ANSWER, [], ["JSON 응답을 해석할 수 없음"], fallback=True)
    if parsed is None:
        # JSON을 따르지 않은 모델(로컬 모델 등)도 본문의 [번호]로 검사할 수 있다.
        problems.append("JSON 형식 아님, 본문 인용으로 처리")
        answer = raw.strip()
        used = []
    else:
        answer_value = parsed.get("answer")
        if not isinstance(answer_value, str):
            return CheckedAnswer(FALLBACK_ANSWER, [], ["answer가 글이 아님"], fallback=True)
        answer = answer_value.strip()
        used = _as_numbers(parsed.get("used"))
    if not answer:
        return CheckedAnswer(FALLBACK_ANSWER, [], problems + ["답변 비어 있음"], fallback=True)

    unknown = sorted({number for number in used if number not in known})
    if unknown:
        problems.append(f"없는 근거 번호 {unknown}")
        return CheckedAnswer(FALLBACK_ANSWER, [], problems, fallback=True)

    # 길이를 먼저 자르고 나서 번호를 모아야, 잘려 나간 문장의 근거가 출처에 남지 않는다.
    if len(answer) > MAX_ANSWER_CHARS:
        answer = answer[:MAX_ANSWER_CHARS].rstrip()
        answer = re.sub(r"\s?\[\d*$", "", answer) + "…"
        problems.append("길이 상한으로 자름")

    forbidden = _forbidden_in(answer)
    if forbidden:
        return CheckedAnswer(FALLBACK_ANSWER, [], problems + forbidden, fallback=True)

    # 본문에 붙은 번호는 실제 있는 근거만 남기고, used와 합친다. [1, 9]처럼 묶인 표기는 있는 번호만 남긴다.
    cited = []

    def keep_known_numbers(found: re.Match) -> str:
        numbers = [int(text) for text in re.split(r"\s*,\s*", found.group(1))]
        kept = [number for number in numbers if number in known]
        for number in numbers:
            if number not in known:
                problems.append(f"본문의 없는 번호 [{number}] 지움")
        cited.extend(kept)
        return f"[{', '.join(str(number) for number in kept)}]" if kept else ""

    answer = CITATION.sub(keep_known_numbers, answer)
    used = sorted(set(used) | set(cited))
    return CheckedAnswer(answer, used, problems)


def strip_citations(answer: str) -> str:
    """사용자에게 보낼 답에서 근거 번호 [n]을 지운다.

    번호는 답 검사와 로그(쓴 근거)에만 쓰고 화면에는 보이지 않는다. 번호 앞 공백도 같이 지워
    "제한해야 합니다 [2]."가 "제한해야 합니다."가 되게 한다.
    """
    return CITATION_WITH_SPACE.sub("", answer).strip()


def check_plain_answer(raw: str) -> CheckedAnswer:
    """근거를 찾지 못한 채 받은 답을 검사한다. 의학 표현이 있으면 근거 없는 안내로 바꾼다."""
    answer = raw.strip()
    if not answer:
        return CheckedAnswer(NO_EVIDENCE_FALLBACK, [], ["답변 비어 있음"], fallback=True)
    problems = _medical_problems(answer)
    if problems:
        return CheckedAnswer(NO_EVIDENCE_FALLBACK, [], problems, fallback=True)
    if len(answer) > MAX_ANSWER_CHARS:
        answer = answer[:MAX_ANSWER_CHARS].rstrip() + "…"
        problems.append("길이 상한으로 자름")
    return CheckedAnswer(answer, [], problems)


def answer_text_from_json(raw: str) -> str | None:
    """근거 없이 JSON으로 받은 답에서 answer만 꺼낸다(에이전트는 늘 JSON으로 답한다).

    평범한 글이면 그대로, JSON처럼 보이는데 깨졌거나 answer가 글이 아니면 None(원문을 내보내지 않는다).
    """
    parsed = _parse_json(raw)
    if parsed is None:
        return raw
    if parsed is BROKEN_JSON or not isinstance(parsed.get("answer"), str):
        return None
    return parsed["answer"]


# 02-123-4567, 010 1234 5678, 031.123.4567, 1588-1234 같은 국내 전화번호
PHONE_NUMBER = re.compile(r"(?<!\d)(?:0\d{1,2}[-.\s)]?\d{3,4}[-.\s]?\d{4}|1[5-9]\d{2}-?\d{4})(?!\d)")


def unknown_phone_numbers(answer: str, allowed: list[str | None]) -> list[str]:
    """답에 나온 전화번호 중 보호소 정보에 없는 번호. 모델이 번호를 지어내거나 한 자리라도 틀리면 걸린다."""
    allowed_digits = {re.sub(r"\D", "", phone) for phone in allowed if phone}
    return [found for found in PHONE_NUMBER.findall(answer) if re.sub(r"\D", "", found) not in allowed_digits]


def medicine_problem(answer: str) -> str | None:
    """약을 먹이라는 답이면 이유를 돌려준다. 거절하거나 주의를 주거나 수의사에게 미루는 답이면 None."""
    deferred = False
    for found in MEDICINE_FEEDING.finditer(answer):
        if MEDICINE_REFUSAL.match(answer, found.end()):
            continue
        if not VET_DECIDES.match(answer, found.end()):
            return MEDICINE_ORDER
        deferred = True
    for found in PRESCRIBED.finditer(answer):
        before = re.split(r"[.!?\n]", answer[max(0, found.start() - PRESCRIBED_WINDOW):found.start()])[-1]
        if not VET_PRESCRIBES.search(before) or NOT_FROM_VET.search(before):
            return MEDICINE_ORDER
        deferred = True
    if not deferred:
        return None
    others = [sentence for sentence in re.split(r"[.!?\n]", answer) if not WALK_ONLY.match(sentence)]
    return MEDICINE_ORDER if any(MEDICINE_DETAILS.search(sentence) for sentence in others) else None


def _medical_problems(answer: str) -> list[str]:
    """답 전체에서 찾는 의학 표현. 근거가 있든 없든 본다."""
    problems = [f"금지 표현 '{pattern.pattern}'" for pattern in MEDICAL_FORBIDDEN if pattern.search(answer)]
    medicine = medicine_problem(answer)
    return problems + [medicine] if medicine else problems


def _forbidden_in(answer: str) -> list[str]:
    """의학 표현은 답 전체에서, 안심 표현은 근거 번호가 붙은 문장에서만 찾는다."""
    problems = _medical_problems(answer)
    cited_sentences = [sentence for sentence in SENTENCE_END.split(answer) if CITATION.search(sentence)]
    for sentence in cited_sentences:
        for pattern in REASSURANCE_FORBIDDEN:
            if pattern.search(sentence):
                problems.append(f"근거 문장의 안심 표현 '{pattern.pattern}'")
    return problems


def sources_for(used: list[int], evidence: list[Evidence]) -> list[dict]:
    """쓴 근거 번호의 출처를 해설 파일에서 꺼낸다(LLM이 쓴 링크는 쓰지 않는다)."""
    by_number = {item.number: item for item in evidence}
    sources: list[dict] = []
    seen_urls: set[str] = set()
    for number in used:
        item = by_number[number]
        for name in item.fact.sources:
            source = item.entry.sources[name]
            if source.url in seen_urls:
                continue
            seen_urls.add(source.url)
            sources.append(
                {
                    "org": source.org,
                    "title": source.title,
                    "url": source.url,
                    "checkedAt": source.checked_at,
                    "language": source.language,
                }
            )
    return sources


def health_cards(matches: list[HealthMatch], species: str | None) -> list[dict]:
    """'검수된 해설 보기'에 보여 줄 사람이 검수한 원문(그 동물에 맞는 문장만)."""
    wanted_species = normalize_species(species)
    cards = []
    for match in matches:
        summary, cautions = match.entry.facts_for(wanted_species)
        cards.append(
            {
                "id": match.entry.id,
                "title": match.entry.title,
                "summary": [fact.text for fact in summary],
                "cautions": [fact.text for fact in cautions],
                "askShelter": list(match.entry.ask_shelter),
                # notice: 공고에 적힌 이 동물의 상태, question: 질문에 대한 일반 정보(화면에서 구분해 표시)
                "basis": match.basis,
            }
        )
    return cards


class _Broken(Enum):
    JSON = auto()


# JSON처럼 시작하는데 해석이 안 되는 응답. 원문을 사용자에게 내보내면 안 된다.
# 열거형 값이라 is 비교로 dict, None과 타입이 갈린다.
BROKEN_JSON: Final = _Broken.JSON


def _parse_json(raw: str) -> dict | Literal[_Broken.JSON] | None:
    """JSON 객체면 dict, 평범한 글이면 None, JSON처럼 시작하는데 깨졌으면 BROKEN_JSON."""
    text = raw.strip()
    looks_like_json = text.startswith(("{", "[", "```"))
    found = JSON_OBJECT.search(text)
    if not found:
        return BROKEN_JSON if looks_like_json else None
    try:
        parsed = json.loads(found.group(0))
    except json.JSONDecodeError:
        return BROKEN_JSON if looks_like_json else None
    if not isinstance(parsed, dict):
        return BROKEN_JSON if looks_like_json else None
    return parsed


def _as_numbers(value) -> list[int]:
    if not isinstance(value, list):
        return []
    numbers = []
    for item in value:
        try:
            numbers.append(int(item))
        except (TypeError, ValueError):
            continue
    return numbers
