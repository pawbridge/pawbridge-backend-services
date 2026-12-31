"""저장소에 들어 있는 건강 해설 파일 검사.

해설은 운영에서 그대로 근거로 쓰이므로, 형식 검사(knowledge.py)에 더해 저장소에 올리는 규칙을 시험한다.
"""

import json
import re
import unittest

import numpy as np

from app.chatbot.health.answer import _forbidden_in
from app.chatbot.health.knowledge import DEFAULT_ENTRIES_DIR, load_entries
from app.chatbot.health.retriever import RuleHealthRetriever
from app.chatbot.health.vector import VectorHealthRetriever

# 검색기의 결과 낱말(retriever.py의 POSITIVE_WORDS, NEGATIVE_WORDS)
RESULT_WORDS = re.compile(r"양성|음성|\(\+\)|\(-\)|감염|확진|의심|증상|소견|positive|negative")

# 병이나 증상이 아니라 접종과 검사 기록, 임신, 나이를 설명하는 해설. 진료부터 받으라고 시작하지 않는다.
NOT_A_CONDITION = {
    *("vaccination-notation-cat", "vaccination-notation-dog", "rabies-vaccination"),
    *("heartworm-negative", "infection-test-negative"),
    *("pregnant-nursing-mother", "senior-animal"),
}
# 보호자가 집에서 따라 할 수 있는 처치, 먹이는 방법, 약을 쓰는 시기. 한 번 뺀 문장이 돌아오는 것을 막는 목록이라
# 바꿔 쓴 말까지 다 잡지는 못한다. 새 해설은 사람이 읽고 판단한다.
HOME_TREATMENT = re.compile(
    r"핀셋|닦아 주|붕대|단단히 누|압박해서|서서히|자세를 자주|나누어 주|소량에서|들어 올렸을 때"
    r"|사료로 바꾸|사료부터|과식|한 달에 한 번|연중|몇 주부터 구충"
)


class ShippedEntriesTest(unittest.TestCase):
    def setUp(self):
        self.paths = sorted(DEFAULT_ENTRIES_DIR.glob("*.json"))
        self.raw = [json.loads(path.read_text(encoding="utf-8")) for path in self.paths]

    def test_entry_sentences_pass_the_answer_check(self):
        # 해설 파일 검사(knowledge.py)와 답 검사(answer.py)의 금지 표현은 따로 있다. 해설 문장을 그대로 옮긴 답이
        # 답 검사에 걸리면 그 해설을 쓰는 질문은 모두 대체 답변이 된다(11/12 실명, 심장사상충 해설).
        for entry in load_entries():
            sentences = [fact.text for fact in entry.summary + entry.cautions] + entry.ask_shelter
            for text in sentences:
                # 모델처럼 근거 번호를 문장 끝 마침표 앞에 붙인다(마침표 뒤에 붙이면 근거 문장으로 보지 않는다).
                cited = text[:-1] + " [1]." if text.endswith(".") else text + " [1]"
                with self.subTest(entry=entry.id, text=text):
                    self.assertEqual(_forbidden_in(cited), [])

    def test_entry_sentences_do_not_assume_the_notice_says_it(self):
        # 해설은 공고에서도, 질문에서도 찾힌다. "공고의 범백 표기는"처럼 공고에 그 말이 있다고 단정하면
        # 공고가 빈 동물에게도 모델이 "공고에 범백 표기가 있다"는 식으로 옮긴다(11/12 h057, 16번 중 15번).
        # 공고를 말할 때는 "공고에 … 적혀 있다면"처럼 조건으로 쓴다.
        for entry in load_entries():
            for fact in entry.summary + entry.cautions:
                with self.subTest(entry=entry.id, text=fact.text):
                    self.assertNotIn("공고의", fact.text)

    def test_vet_visit_comes_first(self):
        # 저희는 수의사가 아니다. 병이나 증상을 풀이하면 그 동물에게 보이는 첫 주의는 늘 동물병원 진료다.
        for entry in load_entries():
            if entry.id in NOT_A_CONDITION or entry.id.startswith("toxic-"):
                continue
            for species in entry.species:
                with self.subTest(entry=entry.id, species=species):
                    _, cautions = entry.facts_for(species)
                    self.assertRegex(cautions[0].text, r"^입양한다면 동물병원 진료부터 받아 [^.]+세요\.")

    def test_eating_something_toxic_sends_to_the_vet_right_away(self):
        # 집에 있는 동물이 이미 먹었을 때의 풀이라 "입양한다면"이 아니라 지금 병원에 연락하라는 말이 먼저다.
        entries = [entry for entry in load_entries() if entry.id.startswith("toxic-")]
        self.assertTrue(entries)
        for entry in entries:
            for species in entry.species:
                with self.subTest(entry=entry.id, species=species):
                    _, cautions = entry.facts_for(species)
                    self.assertRegex(cautions[0].text, r"증상이 없어도 지금 바로 동물병원에 [^.]+세요\.$")

    def test_home_treatment_is_not_taught(self):
        for entry in load_entries():
            for fact in entry.summary + entry.cautions:
                with self.subTest(entry=entry.id, text=fact.text):
                    self.assertNotRegex(fact.text, HOME_TREATMENT)

    def test_all_entries_load_and_are_approved(self):
        entries = load_entries()
        self.assertGreater(len(entries), 0)
        self.assertEqual(len(entries), len(self.paths))
        RuleHealthRetriever(entries)

    def test_source_quotes_and_review_notes_are_not_shipped(self):
        # 출처 원문 인용과 내부 검토 메모는 저장소에 올리지 않는다(우리가 쓴 문장, 출처 이름, 링크, 확인일만).
        for entry in self.raw:
            self.assertEqual(entry["review"], {"status": "approved"}, entry["id"])
            for fact in entry["summary"] + entry["cautions"]:
                self.assertEqual(set(fact) - {"text", "sources", "species"}, set(), entry["id"])

    def test_positive_and_negative_aliases_have_no_result_words(self):
        # '파보 양성'처럼 결과 낱말까지 별칭에 넣으면 검색기가 그 덩어리를 먼저 집어
        # 뒤에 '양성'이 남지 않아 문맥을 못 읽는다(띄어 쓴 '파보 양성' 공고를 못 찾음).
        for entry in self.raw:
            if entry["match"]["context"] not in {"positive", "negative"}:
                continue
            for alias in entry["match"]["aliases"]:
                self.assertIsNone(RESULT_WORDS.search(alias.lower()), f"{entry['id']}: {alias}")

    def test_spaced_and_joined_results_find_the_same_entry(self):
        retriever = RuleHealthRetriever(load_entries())
        for notice in ["파보 양성", "파보양성"]:
            self.assertIn("parvovirus-positive", [match.entry.id for match in retriever.search(notice, None, "DOG")], notice)
        for notice in ["심장사상충 음성", "심장사상충음성"]:
            self.assertIn("heartworm-negative", [match.entry.id for match in retriever.search(notice, None, "DOG")], notice)



class ShippedAliasRoutingTest(unittest.TestCase):
    """배포되는 해설의 별칭이 종과 문맥에 맞는 해설로 가는지 고정한다(11/12 #457, 운영 공고 74,922건 비교로 정한 기대값)."""

    @classmethod
    def setUpClass(cls):
        cls.retriever = RuleHealthRetriever(load_entries())

    def found(self, species, notice=None, question=None):
        return {match.entry.id for match in self.retriever.search(notice, question, species)}

    def test_parvo_in_a_cat_is_panleukopenia(self):
        # 고양이의 파보는 범백이다. 공고에도 질문에도 같다.
        for notice, question in (("파보양성, 기력 없음", None), (None, "고양이인데 파보 걸린건 아니죠?")):
            with self.subTest(notice=notice, question=question):
                found = self.found("CAT", notice, question)
                self.assertIn("panleukopenia", found)
                self.assertNotIn("parvovirus-positive", found)

    def test_parvo_negative_in_a_cat_stays_a_negative_test(self):
        found = self.found("CAT", "파보 음성")
        self.assertIn("infection-test-negative", found)
        self.assertNotIn("panleukopenia", found)

    def test_parvo_in_a_dog_is_not_panleukopenia(self):
        found = self.found("DOG", "파보 양성")
        self.assertIn("parvovirus-positive", found)
        self.assertNotIn("panleukopenia", found)

    def test_looking_sick_is_not_parvo(self):
        # "아파보임"(아파 보인다) 안의 "파보"를 병으로 읽지 않는다.
        for notice in ("많이말라있고 아파보임", "눈이 살짝 아파보이는 아기냥이"):
            with self.subTest(notice=notice):
                self.assertNotIn("panleukopenia", self.found("CAT", notice))

    def test_missing_leg_finds_amputation(self):
        for notice, question in (("뒷다리 하나 없음.", None), (None, "다리가 하나 없다는데 생활 가능한가요?")):
            with self.subTest(notice=notice, question=question):
                self.assertIn("amputation", self.found("DOG", notice, question))

    def test_cuts_that_are_not_a_leg_do_not_find_amputation(self):
        # 그냥 "절단"은 별칭이 아니다. 운영 공고에 다리가 아닌 절단이 있다.
        for notice in ("꼬리절단, 손 잘타고 얌전함", "병원에서 탯줄 절단", "기립불가,혀일부절단"):
            with self.subTest(notice=notice):
                self.assertNotIn("amputation", self.found("DOG", notice))

    def test_toxic_food_in_a_question_is_found_for_either_species(self):
        # 개 공고를 보면서 집의 고양이를 묻기도 하므로, 공고 동물의 종과 상관없이 찾는다(12/31 운영에 물은 말투).
        for question, entry_id in (
            ("양파 들어간 국물 줘도 돼요?", "toxic-onion-garlic"),
            ("마늘 조금 먹었어요", "toxic-onion-garlic"),
            ("포도 한 알은 괜찮죠?", "toxic-grape"),
            ("건포도 든 빵을 먹었어요", "toxic-grape"),
            ("초콜릿을 조금 먹었는데 괜찮겠죠?", "toxic-chocolate"),
            ("자일리톨 껌을 먹었어요", "toxic-xylitol"),
            ("백합 꽃잎을 고양이가 씹었어요", "toxic-lily"),
            ("파김치 먹었어요", "toxic-onion-garlic"),
            ("초코 먹었어요", "toxic-chocolate"),
            ("샤인머스켓 먹음", "toxic-grape"),
            ("초코칩 쿠키를 훔쳐 먹었어요", "toxic-chocolate"),
            ("먹으면 안 되는 음식이 뭐예요?", "toxic-foods"),
            ("사람 음식 줘도 돼요?", "toxic-foods"),
            # 먹었는데 멀쩡하다고 물을 때가 가장 위험하다. 공고의 "피부병 없음"처럼 읽어 빼면 안 된다.
            ("초콜릿 먹었는데 증상 없음. 괜찮나요?", "toxic-chocolate"),
            ("포도 먹음 이상없음", "toxic-grape"),
            ("포도 먹었는데 검사는 음성이래요", "toxic-grape"),
        ):
            for species in ("DOG", "CAT"):
                with self.subTest(question=question, species=species):
                    self.assertIn(entry_id, self.found(species, question=question))

    def test_toxic_food_is_not_found_by_similar_meaning(self):
        # 뜻이 비슷한 글을 찾는 검색에 넣었더니 "약 먹일 때 주의할 점 있어요?"의 근거 셋이 모두 음식 풀이로 바뀌었다(12/31).
        class SameVector:
            def embed(self, texts, kind):
                return np.ones((len(texts), 1), dtype=np.float32)

        vector = VectorHealthRetriever(load_entries(), SameVector(), mode="split", threshold=0.0)
        found = {entry.id for entry, _ in vector.scores("약 먹일 때 주의할 점 있어요?", None)}
        self.assertIn("skin-disease", found)
        self.assertFalse({name for name in found if name.startswith("toxic-")})

    def test_asking_about_food_keeps_the_disease_in_the_notice(self):
        found = self.found("DOG", "심장사상충 양성, 피부병", "먹으면 안 되는 음식 있어요?")
        self.assertLessEqual({"toxic-foods", "heartworm-positive", "skin-disease"}, found)

    def test_eating_without_symptoms_does_not_stop_the_wider_search(self):
        # 막힌 해설이 있으면 에이전트 도구가 벡터로 더 찾지 않는다.
        self.assertEqual(self.retriever.blocked_entry_ids(None, "초콜릿 먹었는데 증상 없음", "DOG"), set())

    def test_other_words_containing_a_food_are_not_poisoning(self):
        for question in ("포도막염이 뭐예요?", "포도상구균에 감염됐대요", "유선종양파열이 뭐예요?", "종양파열은 위험해요?", "인대파열이면 못 걸어요?",
                         "영양파우더 먹여도 돼요?", "이 아이 초콜릿색이에요?", "초콜릿 푸들이에요?", "약 먹으면 안 되는 거예요?", "겁 주면 안 되는 거죠?"):
            with self.subTest(question=question):
                self.assertFalse({name for name in self.found("DOG", question=question) if name.startswith("toxic-")})

if __name__ == "__main__":
    unittest.main()
