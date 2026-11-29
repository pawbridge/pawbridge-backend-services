"""공고 없이 묻는 질문(메인 화면)도 같은 상담 에이전트로 답하는지, 공고 있는 경로는 그대로인지 본다."""

import hashlib
import os
import unittest
from datetime import date
from unittest.mock import patch

from fastapi.testclient import TestClient

from app.chatbot.agent.service import species_from_words
from app.chatbot.health.retriever import RuleHealthRetriever
from app.chatbot.prompt_builder import (
    AGENT_ANSWER_FORMAT,
    GENERAL_RULES,
    SERVICE_FACTS,
    build_agent_prompt,
    build_general_agent_prompt,
)
from app.chatbot.router import AnimalContext, ShelterContext
from app.entrypoints.chatbot_api import app
from tests.test_chatbot_agent import AGENT_ENV, COUGH, HEARTWORM, RUNNY, FixedProvider, ScriptedChatModel, call, reply

# 2026-11-30 운영 이미지(main 1cb34d1c)의 공고 있는 지시문. 공고 있는 경로는 유료 평가를 거친 문장이라
# 공고 없는 경로를 더하면서 한 글자도 바뀌면 안 된다. 바꾸려면 평가를 다시 하고 이 값을 고친다.
DETAIL_PROMPT_SHA256 = "d82b96d11220fb988a0fe3421aa6da2aa6d1f8059551fef7d90c514e18bca449"


class DetailPromptUnchangedTest(unittest.TestCase):
    def test_detail_agent_prompt_is_byte_for_byte_unchanged(self):
        prompt = build_agent_prompt(
            AnimalContext(species="DOG", breed="믹스견", specialMark="순함", age="2023년생"),
            [],
            "산책은 얼마나 시켜야 하나요?",
            [],
            ShelterContext(shelterName="행복 보호소", shelterPhone="02-123-4567"),
            today=date(2026, 11, 30),
        )

        self.assertEqual(hashlib.sha256(prompt.encode()).hexdigest(), DETAIL_PROMPT_SHA256)


class GeneralAgentPromptTest(unittest.TestCase):
    def test_general_prompt_has_tools_but_no_notice_shelter_or_similar_tool(self):
        prompt = build_general_agent_prompt([], "입양비 지원 받을 수 있나요?", today=date(2026, 11, 30))

        self.assertIn(GENERAL_RULES[0], prompt)
        for fact in SERVICE_FACTS:
            self.assertIn(fact, prompt)
        self.assertIn("search_health", prompt)
        self.assertIn("adoption_guide", prompt)
        self.assertIn("2026년 11월 30일", prompt)
        self.assertNotIn("find_similar_animals", prompt)
        self.assertNotIn("[보호소 정보]", prompt)
        self.assertNotIn("보호동물 공고 요약", prompt)
        self.assertTrue(prompt.endswith(AGENT_ANSWER_FORMAT))


class AgentGraphCacheTest(unittest.TestCase):
    def test_startup_warmup_and_request_calls_share_the_same_graphs(self):
        # 기동 예열은 agent_graph(), agent_graph(include_similar=False)로, 요청은 agent_graph(bool)로 부른다.
        # 부르는 방식이 달라도 그래프는 종류마다 한 번만 만들어져야 한다(#518 리뷰).
        from app.chatbot.agent import graph

        graph._agent_graph.cache_clear()
        self.addCleanup(graph._agent_graph.cache_clear)
        with patch.object(graph, "create_agent", side_effect=lambda *args, **kwargs: object()) as create:
            warm_detail, warm_general = graph.agent_graph(), graph.agent_graph(include_similar=False)
            self.assertIs(graph.agent_graph(True), warm_detail)
            self.assertIs(graph.agent_graph(not True), warm_general)
            self.assertIs(graph.agent_graph(include_similar=True), warm_detail)

        self.assertEqual(create.call_count, 2)


class SpeciesFromWordsTest(unittest.TestCase):
    def test_guesses_species_only_when_one_animal_is_named(self):
        cases = {
            ("강아지가 기침해요",): "DOG",
            ("유기견 입양하려는데 산책은요?",): "DOG",
            ("고양이 모래는 뭘 쓰나요?",): "CAT",
            ("입양 절차가 궁금해요",): None,
            ("생후 3개월이에요",): None,  # "개월"은 개가 아니다
            ("강아지랑 고양이 같이 키워도 되나요?",): None,
            ("기침이 나요", "고양이 입양하려고요"): "CAT",  # 앞 대화도 본다
        }
        for texts, expected in cases.items():
            with self.subTest(texts=texts):
                self.assertEqual(species_from_words(texts), expected)


class GeneralAgentServiceTest(unittest.TestCase):
    def setUp(self):
        self.client = TestClient(app)
        retriever = RuleHealthRetriever([HEARTWORM, COUGH, RUNNY])
        for target in ("app.chatbot.service.health_retriever", "app.chatbot.agent.service.health_retriever"):
            patcher = patch(target, return_value=retriever)
            patcher.start()
            self.addCleanup(patcher.stop)
        self.fixed = FixedProvider()

    def post(self, model, payload, env=None):
        with patch.dict(os.environ, {**AGENT_ENV, **(env or {})}), \
                patch("app.chatbot.service.get_chatbot_provider", return_value=self.fixed), \
                patch("app.chatbot.agent.service.chat_model", return_value=model):
            return self.client.post("/internal/chatbot/messages", headers={"X-Internal-Api-Key": "k"}, json=payload)

    def test_general_question_goes_through_agent_with_two_tools(self):
        model = ScriptedChatModel(turns=[reply("입양은 보호소마다 절차가 달라요.")])

        with self.assertLogs("uvicorn.error", level="INFO") as logs:
            response = self.post(model, {"question": "입양 절차가 어떻게 되나요?"})

        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.json()["answer"], "입양은 보호소마다 절차가 달라요.")
        self.assertEqual(model.calls[0]["tools"], ["search_health", "adoption_guide"])
        first_prompt = model.calls[0]["messages"][0].content
        self.assertIn("메인 화면", first_prompt)
        self.assertNotIn("[보호소 정보]", first_prompt)
        self.assertTrue(any("Chatbot agent: path=agent" in line for line in logs.output))
        self.assertEqual(self.fixed.calls, [])

    def test_detail_question_still_gets_the_similar_tool(self):
        model = ScriptedChatModel(turns=[reply("하루 두 번 산책을 권해요.")])
        payload = {
            "animalId": 41,
            "animalContext": {"species": "DOG", "specialMark": "순함"},
            "shelterContext": {"shelterName": "행복 보호소", "shelterPhone": "02-123-4567"},
            "question": "산책은 얼마나 시켜야 하나요?",
        }

        response = self.post(model, payload)

        self.assertEqual(response.status_code, 200)
        self.assertEqual(model.calls[0]["tools"], ["search_health", "adoption_guide", "find_similar_animals"])

    def test_dog_health_question_finds_dog_evidence(self):
        model = ScriptedChatModel(turns=[call("기침"), reply("기침은 호흡기 감염에서 흔히 보여요.", used=[1])])

        response = self.post(model, {"question": "강아지가 콜록거려요"})

        self.assertEqual(response.status_code, 200)
        body = response.json()
        self.assertEqual(len(body["sources"]), 1)
        self.assertEqual(body["healthCards"][0]["id"], "cough")

    def test_cat_health_question_does_not_get_dog_only_evidence(self):
        model = ScriptedChatModel(turns=[call("기침"), reply("고양이 기침은 동물병원에서 확인해 주세요.")])

        response = self.post(model, {"question": "고양이가 콜록거려요"})

        self.assertEqual(response.status_code, 200)
        body = response.json()
        self.assertEqual(body["sources"], [])
        tool_message = model.calls[1]["messages"][-1].content
        self.assertIn("새로 찾은 건강 해설이 없습니다", tool_message)

    def test_internal_marker_leak_uses_the_general_fallback(self):
        model = ScriptedChatModel(turns=[reply("adoption_guide 결과에 따르면 가능합니다.")])

        response = self.post(model, {"question": "입양비 지원 있어요?"})

        self.assertEqual(response.status_code, 200)
        answer = response.json()["answer"]
        self.assertNotIn("이 아이", answer)
        self.assertIn("보호동물 입양 절차", answer)

    def test_stopped_agent_falls_back_to_the_general_fixed_flow(self):
        model = ScriptedChatModel(turns=[reply("", finish="MAX_TOKENS")])

        response = self.post(model, {"question": "입양 준비물은요?"})

        self.assertEqual(response.status_code, 200)
        self.assertEqual(len(self.fixed.calls), 1)
        self.assertFalse(self.fixed.calls[0]["json_output"])

    def test_rag_mode_without_animal_keeps_the_single_call_general_answer(self):
        model = ScriptedChatModel(turns=[])

        response = self.post(model, {"question": "입양 절차가 궁금해요"}, env={"CHATBOT_MODE": "rag"})

        self.assertEqual(response.status_code, 200)
        self.assertEqual(model.calls, [])
        self.assertEqual(len(self.fixed.calls), 1)


if __name__ == "__main__":
    unittest.main()
