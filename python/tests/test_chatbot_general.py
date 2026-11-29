"""특정 공고 없이 묻는 질문(메인 화면)의 일반 안내 경로."""

import os
import unittest
from unittest.mock import AsyncMock, patch

from fastapi.testclient import TestClient

from app.chatbot.prompt_builder import SERVICE_FACTS, build_general_prompt
from app.chatbot.provider import ChatbotProviderUpstreamError
from app.entrypoints.chatbot_api import app

HEADERS = {"X-Internal-Api-Key": "test-key"}


class GeneralChatbotApiTest(unittest.TestCase):
    def setUp(self):
        self.client = TestClient(app)

    def post(self, payload, env=None):
        values = {"INTERNAL_API_KEY": "test-key", "LLM_PROVIDER": "stub", **(env or {})}
        with patch.dict(os.environ, values, clear=False):
            return self.client.post("/internal/chatbot/messages", headers=HEADERS, json=payload)

    def test_question_without_animal_context_is_answered(self):
        response = self.post({"recentMessages": [], "question": "입양하려면 뭘 준비해야 하나요?"})

        self.assertEqual(response.status_code, 200)
        body = response.json()
        self.assertEqual(body["provider"], "stub")
        self.assertTrue(body["answer"])
        self.assertTrue(body["safetyNotice"])
        self.assertEqual(body["sources"], [])
        self.assertEqual(body["healthCards"], [])

    def test_agent_mode_without_animal_goes_to_the_same_agent(self):
        # 공고가 없어도 에이전트 모드면 같은 상담 에이전트가 답한다(공고 칸과 비슷한 동물 도구만 빠진다).
        answer = {"answer": "a", "safetyNotice": "s", "provider": "p", "sources": [], "healthCards": []}
        with patch("app.chatbot.agent.service.create_agent_message", new=AsyncMock(return_value=answer)) as agent:
            response = self.post(
                {"question": "입양 절차가 어떻게 되나요?"},
                env={"CHATBOT_MODE": "agent", "HEALTH_RAG_ENABLED": "true"},
            )

        self.assertEqual(response.status_code, 200)
        agent.assert_awaited_once()

    def test_medical_answer_is_replaced(self):
        answer = "이 증상이면 하루 5mg을 투여하세요."
        with patch(
            "app.chatbot.stub_provider.StubChatbotProvider.generate_answer",
            new=AsyncMock(return_value=answer),
        ):
            response = self.post({"question": "강아지가 기침해요"})

        self.assertEqual(response.status_code, 200)
        self.assertNotIn("5mg", response.json()["answer"])

    def test_provider_failure_returns_502(self):
        with patch(
            "app.chatbot.stub_provider.StubChatbotProvider.generate_answer",
            new=AsyncMock(side_effect=ChatbotProviderUpstreamError("down")),
        ):
            response = self.post({"question": "입양비가 있나요?"})

        self.assertEqual(response.status_code, 502)

    def test_blank_question_is_rejected(self):
        response = self.post({"question": "   "})

        self.assertEqual(response.status_code, 422)


class GeneralPromptTest(unittest.TestCase):
    def test_prompt_has_service_facts_and_no_notice_section(self):
        prompt = build_general_prompt([], "흰 고양이를 찾아 주세요")

        for fact in SERVICE_FACTS:
            self.assertIn(fact, prompt)
        self.assertIn("포우 AI", prompt)
        self.assertIn("보호동물 검색", prompt)
        self.assertNotIn("보호동물 공고 요약", prompt)
        self.assertTrue(prompt.rstrip().endswith("흰 고양이를 찾아 주세요"))

    def test_prompt_keeps_recent_messages(self):
        class Message:
            def __init__(self, role, content):
                self.role = role
                self.content = content

        prompt = build_general_prompt([Message("user", "고양이 입양 처음이에요")], "준비물은요?")

        self.assertIn("최근 대화:", prompt)
        self.assertIn("user: 고양이 입양 처음이에요", prompt)


if __name__ == "__main__":
    unittest.main()
