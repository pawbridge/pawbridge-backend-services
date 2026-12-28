import unittest

from app.chatbot.health.context import read_context
from app.chatbot.health.knowledge import HealthEntry, load_entries
from app.chatbot.health.retriever import RuleHealthRetriever

SOURCE = {
    "src": {
        "org": "시험 기관",
        "title": "시험 문서",
        "url": "https://example.org/doc",
        "tier": "A",
        "language": "ko",
        "checked_at": "2026-11-06",
    }
}


def make_entry(entry_id, aliases, context, species=("dog",)):
    return HealthEntry.model_validate(
        {
            "id": entry_id,
            "title": entry_id,
            "species": list(species),
            "match": {"aliases": aliases, "context": context},
            "summary": [{"text": "일반 정보입니다.", "sources": ["src"]}],
            "cautions": [{"text": "동물병원 진료가 필요합니다.", "sources": ["src"]}],
            "ask_shelter": [],
            "sources": SOURCE,
            "review": {"status": "approved"},
        }
    )


ENTRIES = [
    make_entry("heartworm-positive", ["심장사상충", "사상충"], "positive"),
    make_entry("heartworm-negative", ["심장사상충", "사상충"], "negative"),
    make_entry("parvovirus-positive", ["파보"], "positive"),
    make_entry("infection-test-negative", ["파보", "코로나", "지알디아"], "negative"),
    make_entry("giardia-positive", ["지알디아"], "positive"),
    make_entry("vaccination-notation-dog", ["종합백신", "코로나장염", "켄넬코프"], "vaccination"),
    make_entry("dog-respiratory", ["켄넬코프"], "positive"),
    make_entry("rabies-vaccination", ["광견병"], "vaccination", species=("dog", "cat")),
    make_entry("skin-disease", ["피부병", "피부염"], "any", species=("dog", "cat")),
    make_entry("cat-upper-respiratory", ["허피스", "콧물", "눈곱"], "any", species=("cat",)),
    make_entry("conjunctivitis", ["결막염", "눈곱"], "any", species=("dog", "cat")),
]


def ids(matches):
    return [match.entry.id for match in matches]


class DetectContextTest(unittest.TestCase):
    def test_negative_after_term(self):
        text = "심장사상충&파보 음성, 종합&광견"
        self.assertEqual(read_context(text, 0, 5).context, "negative")
        self.assertEqual(read_context(text, 6, 8).context, "negative")

    def test_positive_with_hyphen(self):
        text = "사상충-양성, 접종(종합백신/코로나장염/광견병)"
        self.assertEqual(read_context(text, 0, 3).context, "positive")

    def test_inside_vaccine_parentheses(self):
        text = "사상충-양성, 접종(종합백신/코로나장염/광견병)"
        start = text.index("코로나장염")
        self.assertEqual(read_context(text, start, start + 5).context, "vaccination")

    def test_separator_stops_context(self):
        text = "파보, 심장사상충 양성"
        self.assertIsNone(read_context(text, 0, 2).context)


class RuleHealthRetrieverTest(unittest.TestCase):
    def setUp(self):
        self.retriever = RuleHealthRetriever(ENTRIES)

    def test_negative_notice_never_gets_positive_entry(self):
        matches = self.retriever.search("심장사상충&파보 음성, 종합&광견", None, "DOG")
        self.assertEqual(ids(matches), ["heartworm-negative", "infection-test-negative"])

    def test_diseases_negative_in_notice_need_a_negative_result_for_the_searched_disease(self):
        cases = [
            ("심장사상충 음성", "사상충", "DOG", ["heartworm-positive"]),
            ("심장사상충 음성", "사상충 음성", "DOG", ["heartworm-positive"]),
            ("파보, 지알디아 음성", "파보 지알디아", "DOG", ["parvovirus-positive", "giardia-positive"]),
            ("심장사상충 음성", "파보", "DOG", []),  # 공고에 없는 병
            ("파보 음성", "지알디아", "DOG", []),  # 같은 음성 해설을 쓰지만 공고에 없는 병
            ("파보 양성, 지알디아 음성", "지알디아", "DOG", ["giardia-positive"]),
            ("파보 양성, 지알디아 음성", "파보", "DOG", []),
            ("코로나장염 음성", "켄넬코프", "DOG", []),  # 같은 접종 해설을 쓰지만 다른 병
            ("파보 음성. 재검 파보 양성", "파보", "DOG", []),  # 양성으로도 적힌 병
            ("심장사상충 음성", "음성", "DOG", []),
            ("심장사상충 양성", "사상충", "DOG", []),
            ("파보 키트 검사", "파보", "DOG", []),
            ("심장사상충 음성", "사상충", "CAT", []),  # 이 종의 해설이 없다
            (None, "사상충", "DOG", []),
        ]
        for notice, query, species, expected in cases:
            with self.subTest(notice=notice, query=query, species=species):
                found = self.retriever.diseases_negative_in_notice(notice, query, species)
                self.assertEqual(ids(found), expected)
                self.assertTrue(all(match.basis == "question" and match.negative_in_notice for match in found))

    def test_disease_entry_is_the_state_of_the_animal_only_when_the_notice_says_so(self):
        # 질문의 "감염, 증상, 양성" 때문에 찾은 병 해설이 이 동물의 상태(notice)로 들어가면 안 된다.
        cases = [
            ("심장사상충 음성", "심장사상충에 감염되면 어떻게 돼요?", "heartworm-positive", "question", True),
            ("파보 음성", "파보 증상이 뭐예요?", "parvovirus-positive", "question", True),
            ("심장사상충 없음", "심장사상충 증상이 뭐예요?", "heartworm-positive", "question", False),
            ("파보 키트 검사", "파보 양성이면 위험한가요?", "parvovirus-positive", "question", False),
            ("파보 음성", "지알디아가 뭐예요?", "giardia-positive", "question", False),
            ("파보바이러스 집중치료중", "파보 증상이 뭐예요?", "parvovirus-positive", "notice", False),  # 결과는 없어도 앓는다고 적혔다
            ("파보,지알디아키트검사, 피부병 치료중", "파보 증상이 뭐예요?", "parvovirus-positive", "question", False),  # 검사 이름만 적힌 목록
        ]
        for notice, question, entry_id, basis, negative in cases:
            with self.subTest(notice=notice, question=question):
                found = {match.entry.id: match for match in self.retriever.search(notice, question, "DOG")}
                self.assertEqual((found[entry_id].basis, found[entry_id].negative_in_notice), (basis, negative))

    def test_negative_disease_is_not_read_as_positive_next_to_a_positive_one(self):
        found = self.retriever.search("파보 양성, 지알디아 음성", "지알디아도 옮나요?", "DOG")
        self.assertEqual(sorted(ids(found)), ["infection-test-negative", "parvovirus-positive"])

    def test_positive_notice_with_vaccine_list(self):
        notice = "사상충-양성, 접종(종합백신/코로나장염/광견병), 피부병"
        matches = self.retriever.search(notice, None, "DOG")
        # 병이 있는 것(사상충 양성, 피부병)을 접종 표기보다 앞에 두고, 최대 3개라 광견병 표기는 밀린다.
        self.assertEqual(ids(matches), ["heartworm-positive", "skin-disease", "vaccination-notation-dog"])

    def test_vaccine_corona_is_not_infection(self):
        matches = self.retriever.search("접종(코로나장염)", None, "DOG")
        self.assertEqual(ids(matches), ["vaccination-notation-dog"])

    def test_question_without_context_uses_notice_context(self):
        matches = self.retriever.search("심장사상충 음성", "심장사상충이 뭐예요?", "DOG")
        self.assertEqual(ids(matches), ["heartworm-negative"])
        self.assertIn("질문", matches[0].reason)

    def test_question_without_any_context_gets_disease_entry(self):
        matches = self.retriever.search(None, "사상충 있으면 산책해도 돼요?", "DOG")
        self.assertEqual(ids(matches), ["heartworm-positive"])

    def test_longer_alias_wins(self):
        matches = self.retriever.search("심장사상충양성", None, "DOG")
        self.assertEqual(ids(matches), ["heartworm-positive"])

    def test_species_filter(self):
        self.assertEqual(ids(self.retriever.search("콧물", None, "DOG")), [])
        self.assertEqual(ids(self.retriever.search("콧물", None, "CAT")), ["cat-upper-respiratory"])

    def test_shared_alias_returns_every_matching_entry(self):
        self.assertEqual(
            ids(self.retriever.search("눈곱, 콧물", None, "CAT")),
            ["cat-upper-respiratory", "conjunctivitis"],
        )
        self.assertEqual(ids(self.retriever.search("눈곱", None, "DOG")), ["conjunctivitis"])

    def test_other_species_gets_nothing(self):
        self.assertEqual(ids(self.retriever.search("피부병, 콧물", None, "ETC")), [])

    def test_unknown_species_keeps_all(self):
        self.assertEqual(ids(self.retriever.search("콧물", None, None)), ["cat-upper-respiratory"])

    def test_no_terms_returns_empty(self):
        self.assertEqual(self.retriever.search("순함, 사람 좋아함", "보호소 몇 시까지 해요?", "DOG"), [])

    def test_name_without_result_in_notice_is_not_positive(self):
        self.assertEqual(ids(self.retriever.search("8월25일 파보,홍역키트 검사, 종합백신", None, "DOG")), ["vaccination-notation-dog"])

    def test_listed_terms_share_following_result(self):
        self.assertEqual(ids(self.retriever.search("파보, 코로나 음성", None, "DOG")), ["infection-test-negative"])

    def test_non_test_term_does_not_inherit_result(self):
        retriever = RuleHealthRetriever([*ENTRIES, make_entry("mammary-tumor", ["유선종양"], "any")])
        self.assertEqual(
            ids(retriever.search("유선종양,심장사상충 음성", None, "DOG")),
            ["mammary-tumor", "heartworm-negative"],
        )

    def test_question_does_not_guess_positive_when_notice_has_no_result(self):
        matches = self.retriever.search("8월25일 파보,홍역키트 검사", "파보 검사 결과가 뭐예요?", "DOG")
        self.assertNotIn("parvovirus-positive", ids(matches))

    def test_absent_state_gets_nothing(self):
        self.assertEqual(ids(self.retriever.search("외상없음, 피부병 없음", None, "DOG")), [])

    def test_excluded_phrase_is_ignored(self):
        data = make_entry("pregnant-nursing-mother", ["수유", "임신"], "any").model_dump()
        data["match"]["exclude"] = ["수유동", "수유역"]
        retriever = RuleHealthRetriever([HealthEntry.model_validate(data)])
        self.assertEqual(ids(retriever.search("수유동에서 구조됨", None, "DOG")), [])
        self.assertEqual(ids(retriever.search("수유중, 수유역 근처", None, "DOG")), ["pregnant-nursing-mother"])

    def test_confirmed_disease_is_not_pushed_out_by_milder_conditions(self):
        """해설은 3개까지만 쓴다. 양성으로 확인된 병이 앞에 적힌 증상들에 밀려 빠지지 않는다."""
        retriever = RuleHealthRetriever(load_entries())
        found = ids(retriever.search("피부 각질, 마른 편, 치아상태 불량, 심장사상충 양성", None, "DOG"))
        self.assertEqual(found, ["skin-disease", "underweight-malnutrition", "heartworm-positive"])

    def test_no_injury_in_the_notice_blocks_the_injury_note(self):
        """벡터 검색이 외상 해설을 다시 넣지 못하도록 '없음'으로 읽는다."""
        retriever = RuleHealthRetriever(load_entries())
        for notice in ("외상 없음", "외관상 다친곳 없음"):
            with self.subTest(notice=notice):
                self.assertIn("wound-trauma", retriever.blocked_entry_ids(notice, "다친 데 없나요?", "DOG"))
                self.assertEqual(ids(retriever.search(notice, "다친 데 없나요?", "DOG")), [])

    def test_words_about_the_mother_or_the_litter_follow_the_animal_in_the_notice(self):
        """어미 공고의 '새끼'와 새끼 공고의 '어미'에는 해설을 붙이지 않는다. 챗봇이 이 해설을 근거로 쓴다."""
        young, mother = ["neonatal-young"], ["pregnant-nursing-mother"]
        retriever = RuleHealthRetriever(load_entries())
        for species, cases in {
            "DOG": {
                "새끼들은 잘 보살핌": [],
                "새끼랑 둘이 함께 입소": [],
                "새끼와 같이 구조": [],
                "새끼포유중": [],
                "새끼 2개월령": young,
                "어미와 같이 구조된 새끼들중 암컷": young,
                "모견+자매들 입소, 수유중": [],
                "모견 동시입소, 수유시기": [],
                "모견+자매들 입소, 피부병, 수유중": ["skin-disease"],
                "어미(34번, 8kg)가 임신한채 구조되어 보호소에서 출산": [],
                "임신중인어미견": mother,
            },
            "CAT": {
                "수유자묘": young,
                "수유냥 5주 추정": young,
                "분유 수유 중입니다": young,
                "사람을 경계함,자묘 수유중": mother,
                "어미 고양이 로드킬로 자연사": [],
            },
        }.items():
            for notice, expected in cases.items():
                with self.subTest(notice=notice):
                    self.assertEqual(ids(retriever.search(notice, None, species)), expected)

    def test_phrase_excluded_in_notices_is_still_answered_as_question(self):
        """'새끼 3마리와 입소'는 이 동물이 새끼라는 말이 아니지만, '새끼 3마리 있나요?'라는 질문에는 새끼 해설로 답한다."""
        retriever = RuleHealthRetriever(load_entries())
        for notice, question, entry_id in (
            ("새끼 3마리와 함께 입소", "새끼 3마리 있나요?", "neonatal-young"),
            ("새끼들을 잘 돌봄", "새끼들을 어떻게 돌봐야 하나요?", "neonatal-young"),
            ("BCS 7/9", "BCS 7이면 비만인가요?", "underweight-malnutrition"),
            ("진드기 목걸이 착용", "진드기 목걸이 효과 있나요?", "external-parasites"),
        ):
            with self.subTest(notice=notice):
                self.assertEqual(ids(retriever.search(notice, None, "DOG")), [])
                self.assertEqual(ids(retriever.search(notice, question, "DOG")), [entry_id])

    def test_run_together_terms(self):
        self.assertEqual(ids(self.retriever.search("심장사상충양성입니다", None, "DOG")), ["heartworm-positive"])
        self.assertEqual(ids(self.retriever.search("심장사상충음성입니다", None, "DOG")), ["heartworm-negative"])

    def test_absent_word_far_away_belongs_to_other_term(self):
        matches = self.retriever.search("허피스로 기력이 없고 눈에 염증", None, "CAT")
        self.assertIn("cat-upper-respiratory", ids(matches))

    def test_prevention_medicine_is_not_disease(self):
        self.assertEqual(ids(self.retriever.search("사상충+진드기 예방약복용", None, "DOG")), [])

    def test_single_letter_alias_needs_boundary(self):
        retriever = RuleHealthRetriever([make_entry("external-parasites", ["옴", "진드기"], "any")])
        self.assertEqual(ids(retriever.search("목쪽에 진물이 나옴", None, "DOG")), [])
        self.assertEqual(ids(retriever.search("옴, 피부병", None, "DOG")), ["external-parasites"])

    def test_space_separated_results_belong_to_their_own_term(self):
        self.assertEqual(ids(self.retriever.search("심장사상충 양성 파보 음성", None, "DOG")), ["heartworm-positive", "infection-test-negative"])
        self.assertNotIn("heartworm-negative", ids(self.retriever.search("심장사상충 치료중 파보 음성", None, "DOG")))

    def test_basis_tells_notice_state_from_general_question(self):
        only_question = self.retriever.search("순함", "심장사상충 있으면 어떡해요?", "DOG")
        self.assertEqual([(match.entry.id, match.basis) for match in only_question], [("heartworm-positive", "question")])
        in_notice = self.retriever.search("심장사상충 양성", "심장사상충 치료 오래 걸려요?", "DOG")
        self.assertEqual([match.basis for match in in_notice], ["notice"])

    def test_question_synonym_follows_notice_context(self):
        matches = self.retriever.search("심장사상충 음성", "사상충 걱정돼요", "DOG")
        self.assertEqual(ids(matches), ["heartworm-negative"])

    def test_vaccine_word_after_next_alias_still_counts(self):
        self.assertEqual(ids(self.retriever.search("광견병 종합백신 접종", None, "DOG")), ["rabies-vaccination", "vaccination-notation-dog"])
        self.assertEqual(ids(self.retriever.search("심장사상충 양성 종합백신 접종", None, "DOG")), ["heartworm-positive", "vaccination-notation-dog"])

    def test_vaccine_word_before_term_does_not_hide_its_own_result(self):
        cases = {
            "종합백신 1차 접종, 사상충 음성": ["heartworm-negative", "vaccination-notation-dog"],
            "종합백신 접종 사상충 양성": ["heartworm-positive", "vaccination-notation-dog"],
            "종합백신 접종, 피부병": ["skin-disease", "vaccination-notation-dog"],
            "예방접종 광견병": ["rabies-vaccination"],
        }
        for notice, expected in cases.items():
            with self.subTest(notice=notice):
                self.assertEqual(ids(self.retriever.search(notice, None, "dog")), expected)

    def test_question_about_a_listed_vaccine_is_not_this_animals_disease(self):
        retriever = RuleHealthRetriever(ENTRIES + [make_entry("panleukopenia", ["범백"], "any", species=("cat",))])
        notice, question = "종합백신, 범백 접종", "범백 걸렸나요?"
        self.assertNotIn("panleukopenia", ids(retriever.search(notice, question, "cat")))
        self.assertIn("panleukopenia", retriever.blocked_entry_ids(notice, question, "cat"))

    def test_question_words_do_not_deny_the_condition(self):
        cases = {
            "피부병 없나요?": "skin-disease",
            "피부병 없는 건가요?": "skin-disease",
            "피부병 없이 건강한가요?": "skin-disease",
            "피부병 이상 없나요?": "skin-disease",
            "사상충 감염되지 않은 건가요?": "heartworm-positive",
            "파보 항체 양성이면 뭔가요?": "parvovirus-positive",
            "광견병 접종 필요한가요?": "rabies-vaccination",
            "광견병 미접종이면 불법인가요?": "rabies-vaccination",
        }
        for question, expected in cases.items():
            with self.subTest(question=question):
                self.assertEqual(ids(self.retriever.search(None, question, "dog")), [expected])

    def test_question_mentions_a_vaccine_before_a_disease(self):
        cases = {
            "접종해도 파보 걸리나요?": "parvovirus-positive",
            "도포했는데 피부병 생겼어요": "skin-disease",
        }
        for question, expected in cases.items():
            with self.subTest(question=question):
                self.assertEqual(ids(self.retriever.search(None, question, "dog")), [expected])

    def test_result_in_notice_wins_over_an_earlier_unsettled_mention(self):
        retriever = RuleHealthRetriever(ENTRIES + [make_entry("panleukopenia", ["범백"], "any", species=("cat",))])
        cases = {
            ("범백 검사 완료, 범백 양성", "범백 걸렸나요?"): "panleukopenia",
            ("광견병 2차 접종 예정, 광견병 1차 접종 완료", "광견병 맞았나요?"): "rabies-vaccination",
        }
        for (notice, question), expected in cases.items():
            with self.subTest(notice=notice):
                [match] = retriever.search(notice, question, "cat")
                self.assertEqual((match.entry.id, match.basis), (expected, "notice"))

    def test_question_about_an_unsettled_term_gets_general_information(self):
        """공고에 '검사 예정', '미접종'만 있으면 이 동물의 상태는 아니지만, 그 낱말이 무엇인지는 답한다."""
        retriever = RuleHealthRetriever(ENTRIES + [make_entry("panleukopenia", ["범백"], "any", species=("cat",))])
        cases = {
            ("범백 검사 예정", "범백이 뭐예요?"): ("panleukopenia", "question"),
            ("광견병 미접종", "광견병이 뭐예요?"): ("rabies-vaccination", "question"),
            (None, "범백 검사했나요?"): ("panleukopenia", "question"),
        }
        for (notice, question), expected in cases.items():
            with self.subTest(notice=notice):
                [match] = retriever.search(notice, question, "cat")
                self.assertEqual((match.entry.id, match.basis), expected)

    def test_absent_after_positive_word(self):
        self.assertEqual(ids(self.retriever.search("파보 의심 없음, 피부병 증상 없음", None, "DOG")), [])

    def test_notice_results_keep_disease_entries_before_vaccination(self):
        notice = "접종(종합백신/코로나장염/광견병), 피부병, 사상충 양성, 파보 양성"
        self.assertEqual(ids(self.retriever.search(notice, None, "DOG")), ["skin-disease", "heartworm-positive", "parvovirus-positive"])

    def test_at_most_three_results(self):
        notice = "사상충 양성, 파보 양성, 지알디아 양성, 피부병"
        self.assertEqual(len(self.retriever.search(notice, None, "DOG")), 3)


class KnowledgeValidationTest(unittest.TestCase):
    def test_forbidden_phrase_rejected(self):
        with self.assertRaises(ValueError):
            HealthEntry.model_validate(
                {
                    **make_entry("x", ["x"], "any").model_dump(),
                    "summary": [{"text": "완치됩니다.", "sources": ["src"]}],
                }
            )

    def test_facts_for_species(self):
        data = make_entry("x", ["x"], "any", species=("dog", "cat")).model_dump()
        data["summary"].append({"text": "고양이에만 해당합니다.", "sources": ["src"], "species": ["cat"]})
        entry = HealthEntry.model_validate(data)
        dog_summary, _ = entry.facts_for("dog")
        cat_summary, _ = entry.facts_for("cat")
        self.assertEqual(len(dog_summary), 1)
        self.assertEqual(len(cat_summary), 2)

    def test_fact_species_must_be_in_entry(self):
        data = make_entry("x", ["x"], "any", species=("dog",)).model_dump()
        data["summary"][0]["species"] = ["cat"]
        with self.assertRaises(ValueError):
            HealthEntry.model_validate(data)

    def test_needs_tier_a_source(self):
        data = make_entry("x", ["x"], "any").model_dump()
        data["sources"]["src"]["tier"] = "B"
        with self.assertRaises(ValueError):
            HealthEntry.model_validate(data)


if __name__ == "__main__":
    unittest.main()
