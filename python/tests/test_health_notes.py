import os
import unittest
from unittest.mock import patch

from fastapi.testclient import TestClient

from app.chatbot.health.notes import health_notes
from app.chatbot.health.retriever import RuleHealthRetriever
from app.entrypoints.chatbot_api import app
from tests.test_health_retriever import make_entry

ENTRIES = [
    make_entry("heartworm-positive", ["심장사상충", "사상충"], "positive"),
    make_entry("heartworm-negative", ["심장사상충", "사상충"], "negative"),
    make_entry("parvovirus-positive", ["파보"], "positive"),
    make_entry("infection-test-negative", ["파보", "코로나", "FeLV"], "negative", species=("dog", "cat")),
    make_entry("vaccination-notation-dog", ["종합백신", "접종"], "vaccination"),
    make_entry("rabies-vaccination", ["광견병"], "vaccination"),
    make_entry("lethargy", ["기력이 없"], "any"),
    make_entry("prognosis-poor", ["예후가 좋지", "예후 지켜봐"], "any"),
    make_entry("skin-disease", ["피부병", "피부염"], "any", species=("dog", "cat")),
    make_entry("hair-loss", ["탈모"], "any"),
    make_entry("diarrhea-vomiting", ["설사"], "any"),
    make_entry("amputation", ["다리 절단"], "any"),
    make_entry("cat-upper-respiratory", ["허피스", "콧물", "눈곱"], "any", species=("cat",)),
    make_entry("conjunctivitis", ["결막염", "눈곱"], "any", species=("dog", "cat")),
]


class HealthNotesTest(unittest.TestCase):
    """공고 글 하나에서 어떤 표현이 어떤 글자로, 어떤 순서로 나오고 어떤 풀이가 붙는지 본다."""

    def assert_notes(self, cases, species="dog"):
        retriever = RuleHealthRetriever(ENTRIES)
        for notice, expected in cases.items():
            with self.subTest(notice=notice):
                found = health_notes(retriever, notice, species)
                self.assertEqual([(item["text"], [note["id"] for note in item["notes"]]) for item in found], expected)

    def test_text_keeps_result_as_written(self):
        self.assert_notes({
            "착하고 순함, 심장사상충 양성": [("심장사상충 양성", ["heartworm-positive"])],
            "사상충(-), 순함": [("사상충(-)", ["heartworm-negative"])],
            "사상충 키트 검사 음성": [("사상충 키트 검사 음성", ["heartworm-negative"])],
            "피부병 의심": [("피부병 의심", ["skin-disease"])],
            "FeLV（－）": [("FeLV（－）", ["infection-test-negative"])],
        })

    def test_text_starts_at_the_beginning_of_the_word(self):
        self.assert_notes({
            "좌측 뒷다리 절단, 순함": [("뒷다리 절단", ["amputation"])],
            "중성화완료한순한피부병": [("피부병", ["skin-disease"])],
            "사상충음성파보양성": [("파보양성", ["parvovirus-positive"]), ("사상충음성", ["heartworm-negative"])],
        })

    def test_text_does_not_stop_in_the_middle_of_a_phrase(self):
        self.assert_notes({
            "허약하고 기력이 없고 마름": [("기력이 없고", ["lethargy"])],
            "예후가 좋지 않음, 순함": [("예후가 좋지 않음", ["prognosis-poor"])],
            "예후 지켜봐야 함": [("예후 지켜봐야 함", ["prognosis-poor"])],
            "골반 골절로 다리 절단 수술함": [("다리 절단", ["amputation"])],
        })

    def test_vaccine_names_are_never_shown_without_the_vaccine_word(self):
        both = ["vaccination-notation-dog", "rabies-vaccination"]
        self.assert_notes({
            "접종(종합백신/광견병)": [("접종(종합백신/광견병)", both)],
            "1차접종 (광견병), 순함": [("1차접종 (광견병)", both)],
            "접종(종합백신/광견병": [("접종(종합백신/광견병", both)],
            "예방접종 광견병": [("예방접종 광견병", both)],
            "광견병 종합백신 접종": [("광견병 종합백신 접종", ["rabies-vaccination", "vaccination-notation-dog"])],
        })

    def test_terms_sharing_one_result_stay_together(self):
        self.assert_notes({
            "사상충, 파보 음성": [("사상충, 파보 음성", ["heartworm-negative", "infection-test-negative"])],
        })

    def test_neighbours_with_the_same_note_become_one(self):
        self.assert_notes({
            "사상충(-) 파보(-) 코로나(-)": [
                ("사상충(-)", ["heartworm-negative"]),
                ("파보(-) 코로나(-)", ["infection-test-negative"]),
            ],
        })

    def test_note_already_shown_is_not_repeated(self):
        self.assert_notes({
            "피부병, 탈모, 피부염": [("피부병", ["skin-disease"]), ("탈모", ["hair-loss"])],
        })

    def test_parentheses_join_only_the_expression_they_explain(self):
        self.assert_notes({
            "허피스 증상(눈곱,콧물)": [("허피스 증상(눈곱,콧물)", ["cat-upper-respiratory", "conjunctivitis"])],
            "순함(피부병 있음)": [("피부병", ["skin-disease"])],
        }, species="cat")

    def test_disease_comes_first_and_none_is_cut_off(self):
        self.assert_notes({
            "종합백신 1차 접종, 사상충 음성, 피부병, 탈모, 설사, 결막염": [
                ("피부병", ["skin-disease"]),
                ("탈모", ["hair-loss"]),
                ("설사", ["diarrhea-vomiting"]),
                ("결막염", ["conjunctivitis"]),
                ("사상충 음성", ["heartworm-negative"]),
                ("종합백신 1차 접종", ["vaccination-notation-dog"]),
            ],
        })

    def test_note_has_only_sentences_for_the_species(self):
        entry = make_entry("skin-disease", ["피부병"], "any", species=("dog", "cat"))
        for species in ("dog", "cat"):
            entry.summary.append(entry.summary[0].model_copy(update={"text": f"{species} 문장", "species": [species]}))

        [expression] = health_notes(RuleHealthRetriever([entry]), "피부병", "CAT")

        self.assertEqual(expression["notes"][0]["summary"], ["일반 정보입니다.", "cat 문장"])

    def test_nothing_to_explain(self):
        self.assert_notes({None: [], "": [], "순하고 사람을 좋아함": [], "피부병 없음": [], "사상충 검사": []})
        self.assert_notes({"피부병": []}, species="ETC")


@patch.dict(os.environ, {"INTERNAL_API_KEY": "test-key", "HEALTH_RAG_ENABLED": "true"})
class HealthNotesApiTest(unittest.TestCase):
    URL = "/internal/chatbot/health-notes"
    BODY = {"notice": "심장사상충 양성", "species": "DOG"}

    def post(self, key="test-key"):
        return TestClient(app).post(self.URL, json=self.BODY, headers={"X-Internal-Api-Key": key})

    def test_returns_reviewed_note_with_its_sources(self):
        response = self.post()

        self.assertEqual(response.status_code, 200)
        [expression] = response.json()
        self.assertEqual(expression["text"], "심장사상충 양성")
        [note] = expression["notes"]
        self.assertEqual(set(note), {"id", "title", "summary", "cautions", "askShelter", "sources"})
        self.assertEqual(note["id"], "heartworm-positive")
        for name in ("summary", "cautions", "askShelter", "sources"):
            self.assertTrue(note[name], name)
        self.assertEqual(set(note["sources"][0]), {"org", "title", "url", "checkedAt", "language"})
        urls = [source["url"] for source in note["sources"]]
        self.assertEqual(len(urls), len(set(urls)))

    def test_health_rag_switch_turns_it_off(self):
        with patch.dict(os.environ, {"HEALTH_RAG_ENABLED": "false"}):
            response = self.post()

        self.assertEqual((response.status_code, response.json()), (200, []))

    def test_needs_the_internal_key(self):
        self.assertEqual(self.post(key="wrong").status_code, 401)


if __name__ == "__main__":
    unittest.main()
