"""입양 안내 자료와 도구 글. 자료의 주제 이름과 출처 연결이 도구 입력과 맞는지 본다."""

import typing
import unittest

from app.chatbot.agent.adoption import CLOSING, AdoptionTopic, adoption_guide_text, load_guides


class AdoptionGuideTest(unittest.TestCase):
    def test_topic_names_match_the_tool_input(self):
        topics = [item["id"] for item in load_guides()["topics"]]
        self.assertEqual(sorted(topics), sorted(typing.get_args(AdoptionTopic)))

    def test_every_fact_has_a_known_source(self):
        guides = load_guides()
        for item in guides["topics"]:
            for fact in item["facts"]:
                self.assertTrue(fact["sources"], item["id"])
                for name in fact["sources"]:
                    self.assertIn(name, guides["sources"])
                    self.assertTrue(guides["sources"][name]["url"].startswith("https://"))

    def test_text_has_title_facts_sources_and_closing(self):
        # 문장과 숫자는 자료에서 읽어 비교한다. 자료를 고치면 시험도 따라간다.
        guides = load_guides()
        guide = next(item for item in guides["topics"] if item["id"] == "registration")
        text = adoption_guide_text("registration")
        self.assertTrue(text.startswith(f"[입양 안내: {guide['title']}]"))
        for fact in guide["facts"]:
            self.assertIn(f"- {fact['text']}", text)
            for name in fact["sources"]:
                self.assertIn(f"(출처: {guides['sources'][name]['publisher']}", text)
        self.assertTrue(text.endswith(CLOSING))

    def test_unknown_topic_is_not_an_error(self):
        self.assertIn("없습니다", adoption_guide_text("unknown"))


if __name__ == "__main__":
    unittest.main()
