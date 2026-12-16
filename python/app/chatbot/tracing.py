"""챗봇 요청 추적. 질문 하나가 어떤 단계를 거쳐 답이 됐는지를 Phoenix(관측 묶음)에 기록으로 보낸다.

    요청(chatbot.request) ─ 처음 해설 찾기 ─ 에이전트 루프(모델 호출, 도구) ─ 답 검사 ─ [고정 흐름의 모델 호출]

- 에이전트 루프는 LangChain 계측기(openinference-instrumentation-langchain)가 자동으로 기록한다.
- 우리 코드(요청 전체, 처음 해설 찾기, 답 검사, 고정 흐름의 모델 호출)는 함수 위에 traced를 붙여 기록한다.
- CHATBOT_TRACE_ENDPOINT가 비어 있으면 아무것도 걸지 않는다. OpenTelemetry SDK와 계측기도 불러오지 않는다.
- 추적은 답을 막지 않는다. 기록은 뒤에서 묶어 보내고, 수집 서버가 죽었거나 느리면 버린다.
  이 파일의 함수는 추적 쪽 오류를 밖으로 내지 않는다(감싼 함수의 오류는 그대로 올린다).
- 질문, 답, 프롬프트 내용이 기록에 들어간다. 기록은 이 Mac 안의 Phoenix에만 보낸다(LangSmith는 graph.py가 끈다).
"""

import functools
import inspect
import json
import logging
from urllib.parse import urlsplit

from app.settings import ChatbotSettings

logger = logging.getLogger("uvicorn.error")

# OpenInference 기록 종류. Phoenix 화면이 종류에 따라 다르게 보여 준다.
CHAIN = "CHAIN"
RETRIEVER = "RETRIEVER"
GUARDRAIL = "GUARDRAIL"
LLM = "LLM"

INPUT = "input.value"
OUTPUT = "output.value"
_KIND = "openinference.span.kind"

PROJECT_NAME = "pawbridge-chatbot"
# 수집 서버가 응답하지 않을 때 보내기 한 번이 기다리는 시간. 요청 경로가 아니라 뒤에서 도는 전송에만 걸린다.
EXPORT_TIMEOUT_SECONDS = 5
# 보내지 못한 기록을 쌓아 두는 상한. 넘으면 새 기록을 버린다(메모리 512MB 컨테이너에서 쌓이지 않게 작게 둔다).
MAX_QUEUE_SIZE = 512
MAX_EXPORT_BATCH_SIZE = 64

# 켜져 있을 때만 값이 있다. 전역 TracerProvider는 건드리지 않는다.
_provider = None
_tracer = None
_trace_api = None
_instrumentor = None
_warned = False


def start_tracing(span_processor=None) -> bool:
    """기동 때 한 번 부른다. 켰으면 True. 실패해도 기동은 막지 않는다.

    span_processor는 시험이 기록을 직접 받으려고 넘긴다. 운영에서는 설정의 수집 주소로 묶어 보낸다.
    """
    global _provider, _tracer, _trace_api, _instrumentor
    stop_tracing()
    try:
        settings = ChatbotSettings.load()
        endpoint = settings.trace_endpoint.strip()
        if span_processor is None and not endpoint:
            logger.info("Chatbot tracing: disabled (CHATBOT_TRACE_ENDPOINT is empty)")
            return False

        from openinference.instrumentation.langchain import LangChainInstrumentor
        from opentelemetry import trace
        from opentelemetry.sdk.resources import Resource
        from opentelemetry.sdk.trace import TracerProvider

        if span_processor is None:
            from opentelemetry.exporter.otlp.proto.http.trace_exporter import OTLPSpanExporter
            from opentelemetry.sdk.trace.export import BatchSpanProcessor

            key = settings.trace_api_key.strip()
            span_processor = BatchSpanProcessor(
                OTLPSpanExporter(
                    endpoint=endpoint,
                    headers={"authorization": f"Bearer {key}"} if key else None,
                    timeout=EXPORT_TIMEOUT_SECONDS,
                ),
                max_queue_size=MAX_QUEUE_SIZE,
                max_export_batch_size=MAX_EXPORT_BATCH_SIZE,
            )
        provider = TracerProvider(
            resource=Resource.create({"service.name": PROJECT_NAME, "openinference.project.name": PROJECT_NAME})
        )
        provider.add_span_processor(span_processor)
        instrumentor = LangChainInstrumentor()
        instrumentor.instrument(tracer_provider=provider)
        _provider, _tracer, _trace_api, _instrumentor = provider, provider.get_tracer("app.chatbot"), trace, instrumentor
    except Exception as exc:  # noqa: BLE001 - 추적 때문에 챗봇이 못 뜨면 안 된다
        logger.warning("Chatbot tracing: failed to start error=%s", type(exc).__name__)
        stop_tracing()
        return False
    # 주소에 비밀값을 넣지 않지만, 혹시 들어 있어도 로그에는 호스트와 경로만 남긴다.
    target = urlsplit(endpoint)
    logger.info("Chatbot tracing: enabled endpoint=%s%s", target.netloc or "-", target.path)
    return True


def stop_tracing() -> None:
    """종료 때 부른다. 계측을 풀고 남은 기록을 보낸 뒤 닫는다."""
    global _provider, _tracer, _trace_api, _instrumentor
    provider, instrumentor = _provider, _instrumentor
    _provider = _tracer = _trace_api = _instrumentor = None
    for close in (getattr(instrumentor, "uninstrument", None), getattr(provider, "shutdown", None)):
        if close is not None:
            _safely(close)


def traced(name: str, kind: str):
    """함수 실행을 기록 하나로 남긴다. 동기 함수와 async 함수에 모두 쓴다.

    꺼져 있으면 함수를 그대로 부른다. 함수가 낸 오류는 기록에 남기고 그대로 올린다.
    """

    def decorate(function):
        if inspect.iscoroutinefunction(function):

            @functools.wraps(function)
            async def traced_async(*args, **kwargs):
                manager = _open(name, kind)
                if manager is None:
                    return await function(*args, **kwargs)
                try:
                    result = await function(*args, **kwargs)
                except BaseException as exc:
                    _close(manager, exc)
                    raise
                _close(manager, None)
                return result

            return traced_async

        @functools.wraps(function)
        def traced_sync(*args, **kwargs):
            manager = _open(name, kind)
            if manager is None:
                return function(*args, **kwargs)
            try:
                result = function(*args, **kwargs)
            except BaseException as exc:
                _close(manager, exc)
                raise
            _close(manager, None)
            return result

        return traced_sync

    return decorate


def traced_llm(provider: str):
    """고정 흐름 제공자의 generate_answer에 붙인다. 프롬프트, 답, 모델 이름을 LLM 기록으로 남긴다.

    토큰 수는 제공자가 응답을 읽는 곳에서 record_tokens로 더한다(제공자마다 응답 칸 이름이 다르다).
    """

    def decorate(generate_answer):
        @functools.wraps(generate_answer)
        async def recorded(self, prompt, *args, **kwargs):
            record(**{INPUT: prompt, "llm.model_name": getattr(self, "model", None), "llm.provider": provider})
            answer = await generate_answer(self, prompt, *args, **kwargs)
            record(**{OUTPUT: answer})
            return answer

        return traced(f"{provider}.generate_answer", LLM)(recorded)

    return decorate


def record_tokens(prompt, completion) -> None:
    """모델 호출 하나의 입력, 출력 토큰 수를 지금 열려 있는 LLM 기록에 적는다."""
    record(**{"llm.token_count.prompt": prompt, "llm.token_count.completion": completion})


def record(**attributes) -> None:
    """지금 열려 있는 기록에 값을 더한다. 꺼져 있거나 열린 기록이 없으면 아무것도 하지 않는다.

    None은 건너뛴다. 목록은 문자열 목록으로 넣는다.
    """
    if _trace_api is None:
        return
    try:
        span = _trace_api.get_current_span()
        for key, value in attributes.items():
            if value is None:
                continue
            if isinstance(value, (list, tuple, set, frozenset)):
                value = [str(item) for item in value]
            elif not isinstance(value, (str, bool, int, float)):
                value = json.dumps(value, ensure_ascii=False, default=str)
            span.set_attribute(key, value)
    except Exception as exc:  # noqa: BLE001
        _warn(exc)


def record_documents(documents) -> None:
    """찾은 문서를 RETRIEVER 기록에 적는다. documents는 (id, 내용, 점수 또는 None) 묶음들이다."""
    for index, (document_id, content, score) in enumerate(documents):
        prefix = f"retrieval.documents.{index}.document"
        record(**{f"{prefix}.id": document_id, f"{prefix}.content": content, f"{prefix}.score": score})


def trace_id() -> str:
    """지금 요청의 기록 번호(32자리 16진수). 로그 줄에 남겨 Loki에서 Phoenix 기록을 찾는다. 없으면 "-"."""
    if _trace_api is None:
        return "-"
    try:
        context = _trace_api.get_current_span().get_span_context()
        return f"{context.trace_id:032x}" if context.is_valid else "-"
    except Exception as exc:  # noqa: BLE001
        _warn(exc)
        return "-"


def _open(name: str, kind: str):
    """기록을 열고 지금 기록으로 삼는다. 꺼져 있거나 열지 못하면 None."""
    tracer = _tracer
    if tracer is None:
        return None
    try:
        manager = tracer.start_as_current_span(name, attributes={_KIND: kind})
        manager.__enter__()
        return manager
    except Exception as exc:  # noqa: BLE001
        _warn(exc)
        return None


def _close(manager, error: BaseException | None) -> None:
    try:
        if error is None:
            manager.__exit__(None, None, None)
        else:
            # 함수가 낸 오류를 기록에 남긴다. 오류는 부른 쪽이 다시 올린다.
            manager.__exit__(type(error), error, error.__traceback__)
    except Exception as exc:  # noqa: BLE001
        if exc is not error:
            _warn(exc)


def _safely(function) -> None:
    try:
        function()
    except Exception as exc:  # noqa: BLE001
        _warn(exc)


def _warn(exc: Exception) -> None:
    """추적 쪽 오류는 한 번만 알린다. 요청마다 같은 경고가 쌓이지 않게 한다."""
    global _warned
    if not _warned:
        _warned = True
        logger.warning("Chatbot tracing: recording failed error=%s (further failures are not logged)", type(exc).__name__)
