"""챗봇 추적(app/chatbot/tracing.py). 질문 하나가 기록 하나로 남는지, 추적이 답을 막지 않는지 본다."""

import asyncio
import os
import time
import unittest
from unittest.mock import patch

import httpx
from langchain_core.exceptions import ModelAPIError
from openinference.instrumentation.langchain import LangChainInstrumentor
from opentelemetry.sdk.trace import SpanProcessor
from opentelemetry.sdk.trace.export import SimpleSpanProcessor
from opentelemetry.sdk.trace.export.in_memory_span_exporter import InMemorySpanExporter
from opentelemetry.trace import StatusCode

from app.chatbot import tracing
from app.chatbot.agent.breaker import primary_breaker
from app.chatbot.health.answer import NO_EVIDENCE_FALLBACK
import tests.test_anthropic_provider as anthropic_test
import tests.test_chatbot_agent as base
import tests.test_chatbot_agent_fallback as fallback
from tests.test_chatbot_agent import AGENT_ENV, ScriptedChatModel, call, reply

KIND = "openinference.span.kind"


class BrokenProcessor(SpanProcessor):
    """기록을 시작할 때나 끝낼 때마다 실패하는 처리기. 추적 쪽 고장이 답을 막는지 보려고 쓴다."""

    def __init__(self, fail_on: str):
        self.fail_on = fail_on

    def on_start(self, span, parent_context=None):
        if self.fail_on == "start":
            raise RuntimeError("span processor failed on start")

    def on_end(self, span):
        if self.fail_on == "end":
            raise RuntimeError("span processor failed on end")


class ChatbotTracingTest(unittest.TestCase):
    # 기존 에이전트 시험의 준비와 요청 보내기를 그대로 쓴다(클래스를 이름으로 가져오면 그 시험이 한 번 더 돈다).
    post = base.AgentServiceTest.post
    post_and_log = base.AgentServiceTest.post_and_log
    post_with_backup = fallback.FallbackProviderTest.post_with_backup

    def setUp(self):
        base.AgentServiceTest.setUp(self)
        self.backup = fallback.BackupProvider("예비 고정 흐름 답입니다.")
        primary_breaker().reset()
        self.addCleanup(primary_breaker().reset)
        self.exporter = InMemorySpanExporter()

    def trace_on(self, processor=None) -> bool:
        started = tracing.start_tracing(span_processor=processor or SimpleSpanProcessor(self.exporter))
        self.addCleanup(tracing.stop_tracing)
        return started

    def spans(self, name=None, kind=None):
        return [
            span
            for span in self.exporter.get_finished_spans()
            if (name is None or span.name == name) and (kind is None or span.attributes.get(KIND) == kind)
        ]

    def one(self, name):
        found = self.spans(name)
        self.assertEqual(len(found), 1, [span.name for span in self.exporter.get_finished_spans()])
        return found[0]

    def root(self):
        root = self.one("chatbot.request")
        self.assertIsNone(root.parent)
        # 질문 하나의 기록은 모두 한 기록 번호 아래에 있다.
        self.assertEqual({span.context.trace_id for span in self.exporter.get_finished_spans()}, {root.context.trace_id})
        return root

    def test_without_endpoint_nothing_is_instrumented(self):
        with patch.dict(os.environ, {**AGENT_ENV, "CHATBOT_TRACE_ENDPOINT": ""}):
            self.assertFalse(tracing.start_tracing())
        self.addCleanup(tracing.stop_tracing)
        self.assertFalse(LangChainInstrumentor().is_instrumented_by_opentelemetry)
        response, line = self.post_and_log(ScriptedChatModel(turns=[reply("보호소에 물어보세요.")]))
        self.assertEqual(response.status_code, 200)
        self.assertIn(" trace=- ", line)

    def test_agent_question_becomes_one_trace(self):
        self.trace_on()
        model = ScriptedChatModel(turns=[call("기침"), reply("기침이 계속되면 동물병원 진료가 필요합니다 [2].", [2])])
        response, line = self.post_and_log(model)
        body = response.json()

        root = self.root()
        self.assertEqual(root.attributes[KIND], "CHAIN")
        self.assertEqual(root.attributes["input.value"], self.payload["question"])
        self.assertEqual(root.attributes["output.value"], body["answer"])
        self.assertEqual(root.attributes["chatbot.mode"], "agent")
        self.assertEqual(root.attributes["chatbot.path"], "agent")
        self.assertEqual(root.attributes["chatbot.model_calls"], 2)
        self.assertEqual(root.attributes["chatbot.tool_calls"], 1)
        # Loki의 로그 줄에서 Phoenix 기록을 찾을 수 있게 같은 번호를 로그에 남긴다.
        self.assertIn(f" trace={root.context.trace_id:032x} ", line)

        for name, kind in (("find_health_evidence", "RETRIEVER"), ("check_answer", "GUARDRAIL"), ("LangGraph", "CHAIN")):
            span = self.one(name)
            self.assertEqual(span.attributes[KIND], kind)
            self.assertEqual(span.parent.span_id, root.context.span_id)
        check = self.one("check_answer")
        self.assertEqual(check.attributes["output.value"], body["answer"])
        self.assertIs(check.attributes["chatbot.check.fallback"], False)

        llm = sorted(self.spans(kind="LLM"), key=lambda span: span.start_time)
        self.assertEqual(len(llm), 2)
        self.assertEqual(llm[0].attributes["llm.token_count.prompt"], 100)
        self.assertEqual(llm[0].attributes["llm.token_count.completion"], 20)
        self.assertEqual([span.name for span in self.spans(kind="TOOL")], ["search_health"])

    def test_first_evidence_is_listed_on_the_retriever(self):
        self.trace_on()
        self.payload["animalContext"]["specialMark"] = "심장사상충 양성"
        self.post(ScriptedChatModel(turns=[reply("치료 중에는 운동을 제한해야 합니다 [2].", [2])]))
        found = self.one("find_health_evidence").attributes
        self.assertEqual(found["input.value"], self.payload["question"])
        self.assertEqual(found["retrieval.documents.0.document.id"], "heartworm-positive")
        self.assertIn("심장사상충", found["retrieval.documents.0.document.content"])

    def test_replaced_answer_is_marked_on_the_check(self):
        self.trace_on()
        body = self.post(ScriptedChatModel(turns=[reply("010-9999-8888로 전화해 보세요.")])).json()
        self.assertEqual(body["answer"], NO_EVIDENCE_FALLBACK)
        check = self.one("check_answer").attributes
        self.assertIs(check["chatbot.check.fallback"], True)
        self.assertEqual(list(check["chatbot.check.problems"]), ["보호소 정보에 없는 전화번호"])
        self.assertIn("010-9999-8888", check["input.value"])

    def test_dead_collector_does_not_delay_the_answer(self):
        env = {**AGENT_ENV, "CHATBOT_TRACE_ENDPOINT": "http://127.0.0.1:9/v1/traces", "CHATBOT_TRACE_API_KEY": "test-only-trace-key"}
        with patch.dict(os.environ, env):
            self.assertTrue(tracing.start_tracing())
        self.addCleanup(tracing.stop_tracing)
        self.assertTrue(LangChainInstrumentor().is_instrumented_by_opentelemetry)
        started = time.monotonic()
        response = self.post(ScriptedChatModel(turns=[reply("보호소에 물어보세요.")]))
        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.json()["answer"], "보호소에 물어보세요.")
        self.assertLess(time.monotonic() - started, 1.0)

    def test_broken_tracing_does_not_break_the_answer(self):
        for fail_on in ("start", "end"):
            with self.subTest(fail_on=fail_on):
                self.assertTrue(self.trace_on(BrokenProcessor(fail_on)))
                model = ScriptedChatModel(turns=[call("기침"), reply("기침이 계속되면 동물병원 진료가 필요합니다 [2].", [2])])
                response = self.post(model)
                self.assertEqual(response.status_code, 200)
                self.assertEqual(response.json()["answer"], "기침이 계속되면 동물병원 진료가 필요합니다.")

    def test_deadline_closes_the_trace_with_the_stop_reason(self):
        self.trace_on()

        async def hang():
            await asyncio.sleep(5)
            return reply("늦은 답")

        with patch("app.chatbot.agent.service.DEADLINE_SECONDS", 0.4), patch("app.chatbot.agent.graph.MIN_CALL_SECONDS", 0.05):
            response = self.post(ScriptedChatModel(turns=[hang]))
        self.assertEqual(response.status_code, 200)
        root = self.root()
        self.assertEqual(root.attributes["chatbot.path"], "fallback")
        self.assertEqual(root.attributes["chatbot.stop"], "deadline")
        self.assertNotEqual(root.status.status_code, StatusCode.ERROR)
        self.assertEqual(self.one("LangGraph").status.status_code, StatusCode.ERROR)
        # 알려진 한계: 마감에 끊긴 모델 호출은 계측기가 닫지 않아 그 호출의 LLM 기록이 남지 않는다.
        # 계측기를 올린 뒤 이 줄이 실패하면 한계가 없어진 것이니 README의 설명과 함께 고친다.
        self.assertEqual(self.spans(kind="LLM"), [])

    def test_switch_to_backup_stays_in_one_trace(self):
        self.trace_on()
        primary = ScriptedChatModel(turns=[ModelAPIError("529 overloaded")])
        backup = ScriptedChatModel(turns=[reply("보호소에 물어보세요.")])
        response, _ = self.post_with_backup(primary, backup)
        self.assertEqual(response.status_code, 200)
        root = self.root()
        self.assertEqual(root.attributes["chatbot.switch"], "switch")
        self.assertEqual(root.attributes["chatbot.switch.provider"], "stub")
        self.assertEqual(root.attributes["chatbot.path"], "agent")
        self.assertEqual(root.attributes["chatbot.provider"], "openai")
        attempts = self.spans("LangGraph")
        self.assertEqual(len(attempts), 2)
        self.assertEqual({span.parent.span_id for span in attempts}, {root.context.span_id})

    def test_fixed_flow_model_call_is_recorded_with_tokens_and_without_the_key(self):
        self.trace_on()
        key = "test-only-anthropic-key"
        env = {"INTERNAL_API_KEY": "k", "HEALTH_RAG_ENABLED": "true", "CHATBOT_MODE": "rag",
               "LLM_PROVIDER": "anthropic", "ANTHROPIC_API_KEY": key}
        http = httpx.AsyncClient(transport=httpx.MockTransport(
            lambda request: httpx.Response(200, json=anthropic_test.finished("보호소에 확인해 보세요."))))
        with patch.dict(os.environ, env), patch("app.chatbot.anthropic_provider.httpx.AsyncClient", return_value=http):
            response = self.client.post("/internal/chatbot/messages", headers={"X-Internal-Api-Key": "k"}, json=self.payload)
        self.assertEqual(response.json()["answer"], "보호소에 확인해 보세요.")

        root = self.root()
        self.assertEqual(root.attributes["chatbot.mode"], "rag")
        llm = self.one("anthropic.generate_answer")
        self.assertEqual(llm.attributes[KIND], "LLM")
        self.assertEqual(llm.parent.span_id, root.context.span_id)
        self.assertEqual(llm.attributes["llm.model_name"], "claude-haiku-5-5")
        self.assertEqual(llm.attributes["llm.token_count.prompt"], 10)
        self.assertEqual(llm.attributes["llm.token_count.completion"], 5)
        self.assertIn(self.payload["question"], llm.attributes["input.value"])
        self.assertEqual(llm.attributes["output.value"], "보호소에 확인해 보세요.")
        recorded = " ".join(str(value) for span in self.exporter.get_finished_spans() for value in span.attributes.values())
        self.assertNotIn(key, recorded)


if __name__ == "__main__":
    unittest.main()
