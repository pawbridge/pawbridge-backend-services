import os
import unittest
from unittest.mock import patch

from fastapi.testclient import TestClient

from app.chatbot.health.knowledge import load_entries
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
            "파보(-)코로나(-)": [("파보(-)코로나(-)", ["infection-test-negative"])],
            "파보 및 코로나 음성": [("파보 및 코로나 음성", ["infection-test-negative"])],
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


class RealDictionaryTest(unittest.TestCase):
    """실제 사전으로 본다. 같은 낱말이 병, 검사, 백신 이름으로 함께 등록돼 있을 때만 드러나는 경우다."""

    @classmethod
    def setUpClass(cls):
        cls.retriever = RuleHealthRetriever(load_entries())

    def assert_notes(self, cases, species="dog"):
        for notice, expected in cases.items():
            with self.subTest(notice=notice):
                found = health_notes(self.retriever, notice, species)
                self.assertEqual([(item["text"], [note["id"] for note in item["notes"]]) for item in found], expected)

    def test_listed_vaccines_are_not_diseases(self):
        dog, rabies = "vaccination-notation-dog", "rabies-vaccination"
        self.assert_notes({
            "종합백신, 켄넬코프, 코로나 접종": [("종합백신, 켄넬코프, 코로나 접종", [dog])],
            "종합백신/켄넬코프/광견병 접종": [("종합백신/켄넬코프/광견병 접종", [dog, rabies])],
            "종합백신, 광견병 완료": [("종합백신, 광견병 완료", [dog, rabies])],
            "접종: 종합백신, 광견병, 켄넬코프": [("접종: 종합백신, 광견병, 켄넬코프", [dog, rabies])],
            "예방접종: 종합, 코로나, 켄넬코프": [("예방접종: 종합, 코로나, 켄넬코프", [dog])],
            "예방접종 1차 완료 (코로나, 켄넬코프)": [("예방접종 1차 완료 (코로나, 켄넬코프)", [dog])],
            "예방접종/광견병": [("예방접종/광견병", [dog, rabies])],
            "백신: 코로나 켄넬코프 광견병 온순": [("백신: 코로나 켄넬코프 광견병", [dog, rabies])],
            "종합백신, 켄넬코프(1차), 코로나(1차)": [("종합백신, 켄넬코프(1차)", [dog])],
            "종합백신, 켄넬코프 23.5.1 접종": [("종합백신, 켄넬코프", [dog])],
            "종합백신, 켄넬코프 맞음": [("종합백신, 켄넬코프 맞음", [dog])],
            "종합백신 1차 완료 2차 접종 예정": [("종합백신 1차 완료", [dog])],
            "종합백신 완료 광견병 미접종": [("종합백신 완료", [dog])],
            "종합백신 1차 2차 접종 예정": [("종합백신 1차", [dog])],
            "종합백신 1차 맞음 2차 접종 예정": [("종합백신 1차 맞음", [dog])],
            "DHPPL(1차), 2차 접종 예정": [("DHPPL(1차)", [dog])],
            "DHPPL 2차까지 완료, 3차 접종 예정": [("DHPPL 2차까지 완료", [dog])],
            "종합백신(1차) 완료 2차 접종 예정": [("종합백신(1차)", [dog])],
            "종합백신 1차 광견병 미접종": [("종합백신 1차", [dog])],
            "종합백신, 켄넬코프 (1회)": [("종합백신, 켄넬코프 (1회)", [dog])],
            "종합백신, 켄넬코프 각 1회씩": [("종합백신, 켄넬코프", [dog])],
            "종합백신, 켄넬코프 맞았음": [("종합백신, 켄넬코프", [dog])],
            "종합백신, 켄넬코프 '24.11.20": [("종합백신, 켄넬코프", [dog])],
        })
        cat = "vaccination-notation-cat"
        self.assert_notes({
            "종합백신, 범백, 백혈병 접종": [("종합백신, 범백, 백혈병 접종", [cat])],
            "허피스, 칼리시, 범백 접종": [("허피스, 칼리시, 범백 접종", [cat])],
        }, species="cat")

    def test_disease_next_to_a_vaccine_record_stays(self):
        dog, cat = "vaccination-notation-dog", "vaccination-notation-cat"
        self.assert_notes({
            "접종 완료 (사상충 양성)": [("사상충 양성", ["heartworm-positive"]), ("접종", [dog])],
            "예방접종 완료 (피부병 치료중)": [("피부병", ["skin-disease"]), ("예방접종", [dog])],
            "1차접종 탈모 심함": [("탈모", ["hair-loss"]), ("1차접종", [dog])],
            "종합백신, 켄넬코프 11/20 발병": [("켄넬코프", ["dog-respiratory"]), ("종합백신", [dog])],
            "접종 완료 켄넬코프": [("켄넬코프", ["dog-respiratory"]), ("접종", [dog])],
            "접종 후 켄넬코프": [("켄넬코프", ["dog-respiratory"]), ("접종", [dog])],
            "켄넬코프 치료 후 접종": [("켄넬코프", ["dog-respiratory"]), ("접종", [dog])],
            "외부구충제 도포 완료 피부병": [("피부병", ["skin-disease"])],
            "켄넬코프, 종합백신 접종": [("켄넬코프", ["dog-respiratory"]), ("종합백신 접종", [dog])],
        })
        self.assert_notes({
            "종합백신 접종, 허피스 치료중": [("허피스", ["cat-upper-respiratory"]), ("종합백신 접종", [cat])],
            "접종완료, 허피스": [("허피스", ["cat-upper-respiratory"]), ("접종완료", [cat])],
        }, species="cat")

    def test_vaccination_not_done_is_not_a_vaccine_record(self):
        self.assert_notes({
            text: [] for text in ("접종 안함", "광견병 접종 안함", "종합백신 미접종", "예방접종 미완료", "접종 이력 없음", "접종 예정",
                              "예방접종 안되어 있음", "접종 안된 상태", "종합백신 1차 미접종", "종합백신 1차 접종 안함", "종합백신(1차) 접종 안함",
                              "광견병은 미접종", "광견병(미접종)", "종합백신 아직 미접종", "종합백신 예방접종 안함", "접종 하지 않음", "접종(X)")
        })

    def test_negative_and_unknown_results_are_not_diseases(self):
        negative = "infection-test-negative"
        self.assert_notes({
            "범백키트 음성": [("범백키트 음성", [negative])],
            "범백(−)": [("범백(−)", [negative])],
            "범백( - )": [("범백( - )", [negative])],
            "범백-, 순함": [("범백-", [negative])],
            "범백 -, 백혈병 -": [("범백 -, 백혈병 -", [negative])],
            "범백 [음성]": [("범백 [음성]", [negative])],
            "허피스, 칼리시 음성": [],
            "FPV/FIV/FeLV 음성": [("FIV/FeLV 음성", [negative])],
            "범백 검사 예정": [],
            "범백 검사 결과 정상": [],
            "범백 X": [],
        }, species="cat")
        self.assert_notes({
            "심장사상충 감염여부 확인필요": [],
            "임신 여부 확인 안됨": [],
            # 항체는 접종이나 지나간 감염으로도 생겨 지금 병이 있다는 결과가 아니다.
            "파보 항체 양성": [],
            "홍역 항원 음성 항체 양성": [("홍역 항원 음성", [negative])],
        })

    def test_denied_conditions_are_not_shown(self):
        self.assert_notes({text: [] for text in (
            "파보 감염 이력 없음", "파보 감염 안됨", "파보 의심증상 없음", "파보 증상은 없음", "심장사상충 감염되지 않음",
            "피부병 없는 건강한 아이", "피부병 발견되지 않음", "피부병(무)", "피부병 X", "설사 안함", "호흡기 이상 없음",
            "외관상 다친곳 없음", "다친 곳 전혀 없음", "다친 곳은 보이지 않음", "다친데도 없음", "눈 이상무", "절룩거림 없음",
            "슬개골 정상", "구토, 설사 없음", "외상 및 질병 없음", "예후 좋음", "피부병 x 순함",
        )})
        self.assert_notes({
            "외상은 없으나 파행": [("파행", ["lameness"])],
            "파보 양성 증상 없음": [("파보 양성", ["parvovirus-positive"])],
        })

    def test_button_does_not_take_letters_that_belong_to_other_words(self):
        self.assert_notes({
            "중성화 완료\n피부병 치료중": [("피부병", ["skin-disease"])],
            "10.28광견병 접종": [("광견병 접종", ["rabies-vaccination"])],
        })

    def test_wording_found_in_real_notices(self):
        """2026년 11월 보호중 공고 5,998건을 읽고 찾은 표기. 낱말이 다른 뜻으로 쓰인 자리에는 그 풀이를 달지 않는다."""
        dog, rabies = "vaccination-notation-dog", "rabies-vaccination"
        self.assert_notes({
            "종합&광견병 백신, 심장사상충약": [("종합&광견병 백신", [dog, rabies])],
            "종합+코로나 접종": [("종합+코로나 접종", [dog])],
            "광견병, 종합백신 완료(05/13)": [("광견병, 종합백신 완료", [rabies, dog])],
            "피부상태 안좋음": [("피부상태 안좋음", ["skin-disease"])],
            "피부상태 불량": [("피부상태 불량", ["skin-disease"])],
            "피부상태 양호": [],
            "갈색 진드기목걸이 착용": [],
            "사상충예방약복용,진드기구제제": [],
            "BCS 7/9": [],
            "순함, 심장사상충 치료": [("심장사상충 치료", ["heartworm-positive"])],
            "빨간목줄/심장사상충": [("심장사상충", ["heartworm-positive"])],
            "외상 및 염증, 심장사상충": [("외상", ["wound-trauma"]), ("심장사상충", ["heartworm-positive"])],
            "파보, 심장사상충 치료": [("심장사상충 치료", ["heartworm-positive"])],
            "심장사상충 치료제 급여": [],
            "종합백신, 구충제, 심장사상충": [("종합백신", [dog])],
            "옴피부병 심함": [("옴피부병", ["mange", "skin-disease"])],
            "피부가안좋은편": [("피부가안좋은", ["skin-disease"])],
            "가슴쪽 혹.": [("가슴쪽 혹", ["lump-tumor"])],
            "왼쪽다리 혹만져짐": [("혹만져짐", ["lump-tumor"])],
            "왼쪽 혹은 오른쪽 귀": [],
            "같이 들어옴 피부병 있음": [("피부병", ["skin-disease"])],
            "광견병, 종합 백신 완료": [("광견병, 종합 백신 완료", [rabies, dog])],
        })
        self.assert_notes({
            "눈꼽, 콧물": [("눈꼽", ["eye-disease-general"]), ("콧물", ["cat-respiratory-signs"])],
        }, species="cat")

    def test_young_or_mother_is_not_a_health_expression(self):
        """임신, 출산, 새끼는 병이나 증상이 아니라 돌봄 이야기라 버튼으로 만들지 않는다. 함께 적힌 건강 표현은 그대로 나온다."""
        self.assert_notes({
            "임신중인어미견": [],
            "수유중, 새끼 2개월령": [],
            "젖먹이, 어미없이 발견": [],
            "출산 직후, 심장사상충 감염": [("심장사상충 감염", ["heartworm-positive"])],
            "새끼 강아지, 저체온": [("저체온", ["hypothermia"])],
            "저체중": [("저체중", ["underweight-malnutrition"])],
            "상처(임신중)": [("상처", ["wound-trauma"])],
        })

    def test_other_words_containing_an_alias_are_not_that_condition(self):
        self.assert_notes({
            "두귀가 처짐, 순함": [],
            "유선 처짐": [],
            "췌장염 병원 치료중": [],
            "이마신생물, 짖음": [("이마신생물", ["lump-tumor"])],
            "뒷다리에 힘이 없음": [],
            "함부로 만지면 다쳐요": [],
            "안 다쳤음": [],
        })

    def test_conditions_written_in_other_ways(self):
        """2026년 10~12월 공고에서 풀이가 있는데도 버튼이 나오지 않던 표기."""
        thin, weak, skin = "underweight-malnutrition", "lethargy", "skin-disease"
        wound, eye, tooth = "wound-trauma", "eye-disease-general", "dental-tartar"
        self.assert_notes({
            "약간 여윔, 온순": [("여윔", [thin])],
            "야윈상태": [("야윈", [thin])],
            "마른 편": [("마른 편", [thin])],
            "작고마른체형": [("작고마른체형", [thin])],
            "많이 야위었고 소심함": [("야위었고", [thin])],
            "많이 말랐으며 순함": [("말랐으며", [thin])],
            "전신쇠약": [("전신쇠약", [weak])],
            "기력 소진": [("기력 소진", [weak])],
            "힘이 없고 웅크리고 있음": [("힘이 없고", [weak])],
            "기립 못함": [("기립 못함", ["recumbency"])],
            "뒷다리 절룩거림": [("절룩거림", ["lameness"])],
            "뒷다리를 저는 듯함": [("뒷다리를 저는", ["lameness"])],
            "피부가약간안좋은편": [("피부가약간안좋은편", [skin])],
            "피부 발적": [("피부 발적", [skin])],
            "알로페시아": [("알로페시아", ["hair-loss"])],
            "콧등 까짐": [("까짐", [wound])],
            "앞다리 찰과상": [("찰과상", [wound])],
            "다친 상태로 입소": [("다친", [wound])],
            "눈 백탁": [("백탁", [eye])],
            "각막혼탁": [("각막혼탁", [eye])],
            "양쪽 눈 상태 안좋음": [("눈 상태 안좋음", [eye])],
            "우안 못뜸": [("우안 못뜸", [eye])],
            "치아상태불량": [("치아상태불량", [tooth])],
            "치아상태 좋지 않음": [("치아상태 좋지 않음", [tooth])],
            "치아상태 양호": [],
            "양쪽 시력 없음": [("시력 없음", ["blindness"])],
            "후지 발목 절단": [("발목 절단", ["amputation"])],
            "묽은변": [("묽은변", ["diarrhea-vomiting"])],
            "자궁허니아": [("자궁허니아", ["hernia"])],
            "사상춤 감염": [("사상춤 감염", ["heartworm-positive"])],
            "순함, 사상춤 치료": [("사상춤 치료", ["heartworm-positive"])],
            "심장 사상충 음성": [("심장 사상충 음성", ["heartworm-negative"])],
        })

    def test_repeated_doses_do_not_stall_the_reader(self):
        """되풀이된 차수에서 정규식이 되돌아가며 멈추지 않는다. 고치기 전에는 16번에 6초가 걸렸다."""
        self.assert_notes({
            "종합백신, 켄넬코프 " + "1차 " * 300 + "가": [
                ("켄넬코프", ["dog-respiratory"]), ("종합백신", ["vaccination-notation-dog"]),
            ],
        })

    def test_condition_stays_when_only_the_next_item_is_denied(self):
        """쉼표나 빗금은 항목을 나누는 표시일 수 있다. 뜻이 둘로 읽히면 병이나 상태를 숨기지 않는다."""
        skin, senior = ("피부병", ["skin-disease"]), ("노령견", ["senior-animal"])
        self.assert_notes({
            "노령견, 질병 없음": [senior],
            "노령견 / 외상 없음 / 온순": [senior],
            "피부병, 특이사항 없음": [skin],
            "피부병, 외상없음": [skin],
            "피부병/외상없음/중성화": [skin],
            "피부병, 가려움 없음": [skin],
            "골절 X레이 확인": [("골절", ["fracture"])],
            "골절 x-ray 확인": [("골절", ["fracture"])],
            "골절 X 레이 촬영 필요": [("골절", ["fracture"])],
            "설사, 장염 없음": [("설사", ["diarrhea-vomiting"])],
            "노령견 및 특이사항 없음": [senior],
            "골절 정상 치료": [("골절", ["fracture"])],
            "피부병 연고 도포중": [skin],
        })

    def test_result_of_another_test_is_not_taken(self):
        negative, positive = ["heartworm-negative"], ["heartworm-positive"]
        self.assert_notes({
            "사상충 음성 바베시아 양성": [("사상충 음성", negative)],
            "사상충(+) 에를리키아(-)": [("사상충(+)", positive)],
            "사상충 양성(자충 음성)": [("사상충 양성", positive)],
            "사상충 양성 치료 후 음성": [("사상충 양성 치료 후 음성", negative)],
            "사상충 1차 양성, 2차 음성, 3차 양성": [("사상충 1차 양성, 2차 음성, 3차 양성", positive)],
            "사상충 음성, 재검사 결과 양성": [("사상충 음성, 재검사 결과 양성", positive)],
            "사상충 양성 → 음성": [("사상충 양성 → 음성", negative)],
            "사상충 음성, 양성 종양": [("종양", ["lump-tumor"]), ("사상충 음성", negative)],
            "사상충+ 치료중": [("사상충+", positive)],
            # 뒤에 나온 양성은 '시', '예정'처럼 아직이라는 말이 없으면 따른다. 모를 때 병을 숨기지 않는다.
            "사상충 1차 음성, 2차 양성으로 치료중": [("사상충 1차 음성, 2차 양성", positive)],
            "사상충 음성, 재검 양성 판정받음": [("사상충 음성, 재검 양성", positive)],
            "사상충 음성 후 양성 가능성 있음": [("사상충 음성", negative)],
            "사상충 의심, 검사 결과 음성": [("사상충 의심, 검사 결과 음성", negative)],
            "사상충 감염검사 음성 온순함": [("사상충 감염검사 음성", negative)],
            # 뒤에 나온 음성은 결과가 나왔다는 말로 끝날 때만 따른다.
            "사상충 양성 판정, 1차 치료 완료, 2차 치료 완료 후 재검 결과 최종 음성 확인 예정": [("사상충 양성", positive)],
            "심장사상충 양성, 치료 후 음성 확인 예정": [("심장사상충 양성", positive)],
            "심장사상충 양성, 재검 음성 시 중성화 예정": [("심장사상충 양성", positive)],
            "사상충 양성 치료 후 음성 나오면 입양 가능": [("사상충 양성", positive)],
            "사상충 양성, 치료 후 음성 아님": [("사상충 양성", positive)],
            "사상충 음성, 재검 양성 시 재상담": [("사상충 음성", negative)],
            "사상충 양성 판정, 재검 음성": [("사상충 양성 판정, 재검 음성", negative)],
            "사상충 양성 치료 완료 후 음성 확인됨": [("사상충 양성 치료 완료 후 음성", negative)],
            "사상충 1차 음성 2차 양성 치료중": [("사상충 1차 음성 2차 양성", positive)],
            "사상충 음성\n검사 결과 양성": [("사상충 음성", negative)],
        })

    def test_vaccine_record_does_not_take_a_disease_on_another_line(self):
        dog, cat = "vaccination-notation-dog", "vaccination-notation-cat"
        self.assert_notes({
            "켄넬코프\n접종완료": [("켄넬코프", ["dog-respiratory"]), ("접종완료", [dog])],
            "접종 1차, 켄넬코프 약 복용중": [("켄넬코프", ["dog-respiratory"]), ("접종", [dog])],
            "1차 접종 완료 2차 접종 예정": [("접종", [dog])],
        })
        herpes = ("허피스", ["cat-upper-respiratory"])
        self.assert_notes({
            "허피스/접종완료": [herpes, ("접종완료", [cat])],
            "허피스 / 종합백신 접종": [herpes, ("종합백신 접종", [cat])],
            "종합백신 1차, 허피스": [herpes, ("종합백신 1차", [cat])],
            "종합백신 접종. 허피스": [herpes, ("종합백신 접종", [cat])],
            "종합백신 접종, 허피스 약먹는중": [herpes, ("종합백신 접종", [cat])],
        }, species="cat")

    def test_positive_results_are_found(self):
        parvo, heartworm = ["parvovirus-positive"], ["heartworm-positive"]
        self.assert_notes({
            "파보키트 양성": [("파보키트 양성", parvo)],
            "홍역키트 음성, 파보키트 양성": [("파보키트 양성", parvo), ("홍역키트 음성", ["infection-test-negative"])],
            "파보+,홍역-": [("파보+", parvo), ("홍역-", ["infection-test-negative"])],
            "사상충 1차 음성 2차 양성": [("사상충 1차 음성 2차 양성", heartworm)],
            "사상충 1차 음성, 2차 양성": [("사상충 1차 음성, 2차 양성", heartworm)],
            "사상충 음성에서 양성으로 전환": [("사상충 음성에서 양성", heartworm)],
            "심장사상충 감염 검사 양성": [("심장사상충 감염 검사 양성", heartworm)],
            "사상충 검사 결과 양성": [("사상충 검사 결과 양성", heartworm)],
            "사상충 감염검사 양성 온순함": [("사상충 감염검사 양성", heartworm)],
            "사상충 감염 여부 (+) 중성화 완료": [("사상충 감염 여부 (+)", heartworm)],
        })
        self.assert_notes({
            # FIV 키트는 항체를 재는 검사다.
            "FIV 항체 양성": [("FIV 항체 양성", ["fiv-positive"])],
            "허피스 검사 후 치료중": [("허피스", ["cat-upper-respiratory"])],
        }, species="cat")

    def test_confirmed_expression_is_kept_when_the_note_is_the_same(self):
        self.assert_notes({
            "모낭충 있음, 옴 감염 확진": [("옴 감염 확진", ["mange"])],
            "파보 의심, 격리중, 파보 키트 양성": [
                ("격리", ["shelter-infection-risk"]), ("파보 키트 양성", ["parvovirus-positive"]),
            ],
        })

    def test_each_note_appears_once(self):
        self.assert_notes({
            "콧물, 결막염, 재채기": [("콧물", ["cat-respiratory-signs"]), ("결막염", ["conjunctivitis"])],
        }, species="cat")

    def test_symptoms_are_not_explained_as_a_disease(self):
        """공고에 증상만 있으면 병 풀이를 붙이지 않는다. 증상 하나에는 그 증상의 풀이 하나만 붙인다."""
        eye, nerve, parasite = "eye-disease-general", "neurologic-signs", "external-parasites"
        both = {
            "눈곱": [("눈곱", [eye])],
            "양 눈 충혈": [("눈 충혈", [eye])],
            "결막충혈": [("결막충혈", [eye])],
            "한쪽 눈 뿌옇게 변함": [("눈 뿌옇게", [eye])],
            "왼쪽 눈 상처": [("눈 상처", [eye])],
            "왼쪽눈상처": [("왼쪽눈상처", [eye])],
            "교통사고로 후지마비": [("후지마비", [nerve])],
            "하반신 마비": [("하반신 마비", [nerve])],
            "진드기 오염": [("진드기", [parasite])],
            "외부기생충 감염": [("외부기생충 감염", [parasite])],
        }
        self.assert_notes({
            **both,
            "감기,콧물,기침": [("감기,콧물,기침", ["dog-respiratory-signs"])],
            "재채기": [("재채기", ["dog-respiratory-signs"])],
            "호흡기 치료 요함": [("호흡기", ["dog-respiratory-signs"])],
            "척추 이상": [],
        })
        self.assert_notes({
            **both,
            "감기,콧물,기침": [("감기,콧물,기침", ["cat-respiratory-signs"])],
            "호흡기 질환 치료중": [("호흡기", ["cat-respiratory-signs"])],
        }, species="cat")

    def test_named_diseases_keep_their_own_note(self):
        self.assert_notes({
            "켄넬코프, 콧물": [("켄넬코프", ["dog-respiratory"]), ("콧물", ["dog-respiratory-signs"])],
            "기관지염": [("기관지염", ["dog-bronchitis"])],
            "디스크 의심": [("디스크 의심", ["paralysis-ivdd"])],
            "결막염, 눈곱": [("결막염", ["conjunctivitis"]), ("눈곱", ["eye-disease-general"])],
            "모낭충": [("모낭충", ["mange"])],
        })
        self.assert_notes({
            "허피스, 콧물": [("허피스", ["cat-upper-respiratory"]), ("콧물", ["cat-respiratory-signs"])],
            "칼리시 양성": [("칼리시 양성", ["cat-upper-respiratory"])],
        }, species="cat")

    def test_symptom_note_does_not_bring_up_a_disease_not_in_the_notice(self):
        """증상만 적힌 공고의 풀이에서는 제목과 모든 문장에 공고에 없는 병 이름을 쓰지 않는다."""
        diseases = "허피스|칼리시|켄넬코프|결막염|각막|백내장|디스크|추간판|홍역|옴|모낭충"
        for species in ("dog", "cat"):
            for notice in ("콧물", "눈곱", "마비", "진드기", "외부기생충"):
                with self.subTest(species=species, notice=notice):
                    [expression] = health_notes(self.retriever, notice, species)
                    [note] = expression["notes"]
                    texts = [note["title"], *note["summary"], *note["cautions"], *note["askShelter"]]
                    self.assertNotRegex(" ".join(texts), diseases)

    def test_vet_visit_comes_first_and_home_treatment_is_not_taught(self):
        """주의는 동물병원 진료로 시작하고, 집에서 하는 처치나 투약 일정을 알려 주지 않는다."""
        notices = {
            "cat": ("콧물", "눈곱", "마비", "진드기", "허피스", "결막염", "각막궤양", "옴 감염"),
            "dog": (
                *("콧물", "눈곱", "마비", "진드기", "켄넬코프", "기관지염"),
                *("결막염", "백내장", "각막궤양", "디스크", "모낭충", "홍역 양성"),
            ),
        }
        for species, texts in notices.items():
            for notice in texts:
                with self.subTest(species=species, notice=notice):
                    [expression] = health_notes(self.retriever, notice, species)
                    [note] = expression["notes"]
                    self.assertIn("동물병원 진료부터", note["cautions"][0].split(".")[0])
                    self.assertNotRegex(
                        " ".join(note["summary"] + note["cautions"]), "핀셋|닦아 주|붕대|한 달에 한 번"
                    )

    def test_parentheses_are_not_cut(self):
        self.assert_notes({
            "사상충(음성)": [("사상충(음성)", ["heartworm-negative"])],
            "심장사상충(양성3기)": [("심장사상충(양성3기)", ["heartworm-positive"])],
            "키트검사(파보,홍역,코로나) 음성": [("키트검사(파보,홍역,코로나) 음성", ["infection-test-negative"])],
            "접종 (종합백신, 사상충(-))": [
                ("접종 (종합백신, 사상충(-))", ["vaccination-notation-dog", "heartworm-negative"]),
            ],
        })

    def test_amputation_is_not_limping(self):
        self.assert_notes({"골절로 다리를 절단": [("골절", ["fracture"]), ("다리를 절단", ["amputation"])]})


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

    def test_too_long_notice_is_refused(self):
        with patch.dict(self.BODY, {"notice": "피" * 2001}):
            self.assertEqual(self.post().status_code, 422)

    def test_needs_the_internal_key(self):
        self.assertEqual(self.post(key="wrong").status_code, 401)


if __name__ == "__main__":
    unittest.main()
