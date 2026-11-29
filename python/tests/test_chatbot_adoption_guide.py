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
            self.assertTrue(item["facts"], item["id"])
            for fact in item["facts"]:
                self.assertTrue(fact["sources"], item["id"])
                for name in fact["sources"]:
                    self.assertIn(name, guides["sources"])
                    self.assertTrue(guides["sources"][name]["url"].startswith("https://"))

    def test_official_figures_stay_as_reviewed(self):
        # 사용자에게 사실로 나가는 공식 수치는 출처와 대조해 검수한 값이다. 자료만 잘못 고쳐 지나가지 않게
        # 이 한 곳에서 고정한다. 제도가 바뀌어 고칠 때는 출처를 다시 확인하고 여기도 함께 고친다.
        texts = {item["id"]: " ".join(fact["text"] for fact in item["facts"]) for item in load_guides()["topics"]}
        for topic, figure in [("cost-support", "최대 15만원"), ("cost-support", "입양 후 6개월 이내"),
                              ("registration", "월령 2개월 이상인 개")]:
            with self.subTest(topic=topic, figure=figure):
                self.assertIn(figure, texts[topic])

    def test_text_has_title_facts_sources_and_closing(self):
        # 도구 글이 자료의 문장과 출처를 빠짐없이 옮기는지 본다. 수치 자체는 위 시험이 지킨다.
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
