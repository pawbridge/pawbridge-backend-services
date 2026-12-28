import re
from datetime import date, datetime, timedelta, timezone

from app.chatbot.health.answer import EVIDENCE_USE_RULES, HEALTH_RULES, NO_EVIDENCE_RULES, format_evidence

UNKNOWN_VALUES = {"", "UNKNOWN", "NONE", "NULL", "N/A", "미상", "모름", "알수없음", "알 수 없음"}

SPECIES_LABELS = {
    "DOG": "강아지",
    "CAT": "고양이",
}

GENDER_LABELS = {
    "MALE": "수컷",
    "FEMALE": "암컷",
}

NEUTERED_LABELS = {
    "YES": "중성화 완료",
    "NO": "중성화 미완료",
}

PROCESS_STATE_LABELS = {
    "PROTECT": "보호 중",
    "ADOPTED": "입양 완료",
    "RETURN": "반환",
    "EUTHANASIA": "안락사",
}

# 공고 항목을 에이전트 프롬프트에 넣을 때 쓰는 한국어 이름과 값. 전에는 "neutered: NO"처럼 요청의 칸 이름과 값을
# 그대로 넣어서 답에 "neutered: NO", "(NO)"가 그대로 나왔다(11/28 시험, Haiku 5.5).
# 고정 흐름은 바꾸지 않는다. 에이전트로만 시험했다. AnimalContext에 칸을 더하면 여기에도 이름을 더한다(시험이 확인한다).
ANIMAL_FIELD_LABELS = {
    "species": "종",
    "breed": "품종",
    "age": "나이",
    "weight": "체중",
    "color": "털색",
    "gender": "성별",
    "neutered": "중성화",
    "specialMark": "보호소가 적은 특징",
    "processState": "공고 상태",
}
ANIMAL_VALUE_LABELS = {
    "species": {**SPECIES_LABELS, "ETC": "기타 동물"},
    "gender": GENDER_LABELS,
    "neutered": {"YES": "완료", "NO": "미완료"},
    "processState": PROCESS_STATE_LABELS,
}

# 한국은 서머타임이 없어 고정 +9시간으로 둔다. 운영 이미지에 시간대 자료(tzdata)가 있는지에 기대지 않는다.
KOREA_TIME = timezone(timedelta(hours=9))
WEEKDAYS = "월화수목금토일"


def today_in_korea() -> date:
    return datetime.now(KOREA_TIME).date()


def _date_lines(today: date) -> list[str]:
    """오늘 날짜와 날짜 계산 규칙. 날짜가 없을 때는 "몇 살이에요?"에 태어난 해만 되풀이하거나 틀린 나이를 말했다(11/28 시험).

    "개월 수는 지어내지 마세요"를 넣었을 때는 나이만 물어도 30번 모두 "개월 수는 알 수 없다"를 덧붙였고,
    "남은 날도 계산하세요"를 넣었을 때는 묻지 않은 "종료일까지 11일"을 덧붙였다(11/29 시험). 그래서 뺐다.
    나이는 모델에게 빼라고 하지 않고 코드가 계산해 나이 줄에 넣는다(_age_with_range).
    """
    return [
        (
            f"오늘은 {today.year}년 {today.month}월 {today.day}일 {WEEKDAYS[today.weekday()]}요일입니다(한국 시간). "
            "요일처럼 날짜 계산이 필요할 때 이 날짜를 쓰세요. 공고 종료일까지 남은 날 수는 물었을 때만 말하세요."
        ),
        # "나이 줄에 범위가 적혀 있다"고 썼을 때는 답에 "공고 나이 줄에 적힌 범위"처럼 이 낱말이 그대로 나왔다(30번 중 12번).
        (
            "공고에 적힌 나이는 태어난 해입니다. 나이 뒤 괄호의 만 나이 범위는 공고에 적힌 것이 아니라 "
            "태어난 해와 오늘 날짜로 계산해 붙인 것입니다. "
            f"나이를 물으면 '{today.year - 3}년생이라 만 2~3살'처럼 답하고, 괄호가 없으면 공고에 적힌 나이만 그대로 말하세요."
        ),
    ]


# 백엔드는 "2023년생"처럼 보낸다. 값 전체가 "2023년생", "2023(년생)", "2025(60일미만)(년생)" 꼴일 때만 태어난 해로 본다.
# 다른 말이 섞인 값("2023년~2024년생", "2023년 11월 입소", "2020(Kg)")은 틀린 범위를 붙일 수 있어 그대로 둔다.
BIRTH_YEAR = re.compile(r"\s*(\d{4})\s*(?:\(\s*\d+\s*일\s*미만\s*\))?\s*(?:년생|\(년생\))\s*")


def _age_with_range(age: str, today: date) -> str:
    """태어난 해 뒤에 만 나이 범위를 붙인다. 예: "2023년생" → "2023년생(만 2~3살)".

    공고에는 태어난 해만 있어 생일이 지났는지 모른다. 해만 빼면 1월에는 지난해 말에 태어난 새끼를 "약 1살"이라고
    하게 되므로 범위로 적는다. 해를 읽지 못하면 그대로 둔다.
    """
    found = BIRTH_YEAR.fullmatch(age)
    if not found:
        return age
    years = today.year - int(found.group(1))
    if years < 0 or years > 40:
        return age
    if years == 0:
        return f"{age}(올해 태어남, 만 1살 미만)"
    return f"{age}(만 {years - 1}~{years}살)"


def _animal_lines(animal_data: dict, today: date) -> list[str]:
    """공고 항목을 '이름: 값' 줄로. 이름과 정해진 값(종, 성별, 중성화, 공고 상태)은 한국어로 바꾸고 나이에는 범위를 붙인다."""
    lines = []
    for key, value in animal_data.items():
        cleaned = _clean_value(value)
        if cleaned is None:
            continue
        shown = ANIMAL_VALUE_LABELS.get(key, {}).get(cleaned.upper(), cleaned)
        if key == "age":
            shown = _age_with_range(shown, today)
        lines.append(f"{ANIMAL_FIELD_LABELS.get(key, key)}: {shown}")
    return lines


def _clean_value(value) -> str | None:
    if value is None:
        return None
    text = str(value).strip()
    if not text or text.upper() in UNKNOWN_VALUES:
        return None
    return text


def _label(mapping: dict[str, str], value: str | None) -> str | None:
    cleaned = _clean_value(value)
    if cleaned is None:
        return None
    return mapping.get(cleaned.upper(), cleaned)


def _format_animal_summary(animal_data: dict, species_labels: dict[str, str] = SPECIES_LABELS) -> str:
    species = _label(species_labels, animal_data.get("species"))
    breed = _clean_value(animal_data.get("breed"))
    age = _clean_value(animal_data.get("age"))
    weight = _clean_value(animal_data.get("weight"))
    color = _clean_value(animal_data.get("color"))
    gender = _label(GENDER_LABELS, animal_data.get("gender"))
    neutered = _label(NEUTERED_LABELS, animal_data.get("neutered"))
    special_mark = _clean_value(animal_data.get("specialMark"))
    process_state = _label(PROCESS_STATE_LABELS, animal_data.get("processState"))

    identity_parts = [part for part in [age, breed or species] if part]
    summary_parts = []
    if identity_parts:
        summary_parts.append(f"이 보호동물은 {' '.join(identity_parts)}입니다.")
    elif species:
        summary_parts.append(f"이 보호동물은 {species}입니다.")

    details = []
    if weight:
        details.append(f"체중은 {weight}")
    if color:
        details.append(f"색상은 {color}")
    if gender:
        details.append(f"성별은 {gender}")
    if neutered:
        details.append(f"중성화 정보는 {neutered}")
    if details:
        summary_parts.append(", ".join(details) + "입니다.")

    if special_mark:
        summary_parts.append(f"특징은 {special_mark}입니다.")
    if process_state:
        summary_parts.append(f"현재 공고 상태는 {process_state}입니다.")

    return " ".join(summary_parts) if summary_parts else "제공된 보호동물 상세 정보가 없습니다."


def _neutralize_brackets(value):
    if isinstance(value, str):
        return value.replace("[", "(").replace("]", ")")
    return value


def build_prompt(animal_context, recent_messages, question: str, health_evidence=None) -> str:
    """챗봇 프롬프트.

    health_evidence가 None이면 건강 해설 RAG를 쓰지 않는 기존 동작이다.
    목록이 있으면 근거 규칙과 근거를 더하고, 빈 목록(찾았지만 근거 없음)이면 의학 정보를 삼가는 규칙을 더한다.
    """
    animal_data = animal_context.model_dump()
    if health_evidence is not None:
        # 공고(보호소 입력)와 질문에 "[1]"이나 "[검수된 건강 근거]"를 넣어 가짜 근거처럼 보이게 하는 것을 막는다.
        animal_data = {key: _neutralize_brackets(value) for key, value in animal_data.items()}
        question = _neutralize_brackets(question)

    sections = _intro_sections(animal_data)
    if health_evidence:
        sections.extend(["\n".join(HEALTH_RULES), "[검수된 건강 근거]", format_evidence(health_evidence)])
    elif health_evidence is not None:
        sections.append("\n".join(NO_EVIDENCE_RULES))
    sections.extend(_conversation_sections(recent_messages, question))
    return "\n\n".join(sections)


# 보호소가 자유롭게 쓴 칸(입양 절차, 운영시간)이 길어도 프롬프트가 한없이 늘지 않게 자른다.
MAX_SHELTER_FIELD_CHARS = 400

SHELTER_LABELS = {
    "shelterName": "보호소 이름",
    "shelterPhone": "전화번호",
    "shelterAddress": "주소",
    "noticeEndDate": "공고 종료일",
    "operatingHours": "운영시간",
    "adoptionProcedure": "보호소가 적은 입양 절차",
}

AGENT_TOOL_RULES = [
    "search_health 도구는 출처가 확인된 건강 해설을 병명이나 증상 낱말로 찾습니다.",
    "질문이 병, 증상, 검사, 접종, 건강 관리에 관한데 아래 [검수된 건강 근거]가 없거나 질문에 맞지 않으면, 답을 쓰기 전에 반드시 이 도구를 먼저 부르세요.",
    "도구를 부르지 않고 '보호소나 동물병원에 문의하세요'로만 답하지 마세요. 그 안내는 도구로도 근거를 찾지 못했을 때만 씁니다.",
    "검색어는 질문 속 표현을 병명이나 증상 낱말로 바꿔 짧게 쓰세요. 예: '콜록거려요'는 '기침'.",
    "근거가 이미 질문에 맞거나 건강과 관계없는 질문이면 도구를 부르지 말고 바로 답하세요.",
    # 되묻기 규칙 넷. 한 줄("모호할 때만 되물으세요")일 때는 여러 뜻으로 읽히는 말에 한 가지로 정해 답했고,
    # 확인하라는 줄만 더하면 분명한 요청에도 되물었다(11/28 시험). 그래서 되묻지 않을 경우를 따로 적는다.
    "오타나 줄임말이 있어도 뜻이 하나로 읽히면 되묻지 말고 바로 답하세요.",
    (
        "사용자의 말이 이 동물이나 입양에 관한 것인데 서로 다른 뜻으로 읽혀 답이 크게 달라지면, 한 가지로 정해 답을 끝내지 말고 "
        "가장 그럴듯한 뜻을 대고 맞는지 한 문장으로 확인하세요. 공고에서 바로 알려 줄 수 있는 사실이 있으면 함께 알려 주세요."
    ),
    (
        "무엇을 원하는지 분명한 말에는 되묻지 마세요. 원하는 것이 지금 공고와 맞지 않으면(다른 종류의 동물을 찾는 경우처럼) "
        "맞지 않는 점을 알리고 바로 할 수 있는 안내를 하세요."
    ),
    (
        "무슨 말인지 알 수 없거나 이 동물, 입양과 관계없는 말이면, "
        "어떤 도움을 원하는지 알기 어렵다고 말하고 도울 수 있는 일을 짧게 알려 주세요."
    ),
    "adoption_guide 도구는 보호소 입양 자격, 공고 기간, 입양비 지원, 입양자 준수사항, 동물등록, 예비입양제의 공식 안내를 주제 이름으로 가져옵니다. 이런 질문에는 이 도구를 부르세요.",
    (
        "find_similar_animals 도구는 지금 공고 동물과 사진 생김새가 비슷한, 공고중이거나 보호중인 다른 동물을 찾습니다. "
        "색, 품종, 나이, 지역 같은 조건으로 찾거나 다른 공고 하나를 골라 조회하지는 못합니다."
    ),
    # 닮은 아이를 묻는 말("비슷한/닮은 + 아이")은 조건이 붙어도 코드가 이 도구를 먼저 부르게 한다(agent/similar.py의
    # asks_for_similar). 그래서 그런 질문에 "부르지 마세요"라고 하지 않고, 조건으로는 거르지 못했다고 알리게 한다.
    (
        "이 아이와 비슷한 아이, 닮은 아이를 묻거나 조건 없이 다른 아이도 소개해 달라는 질문에는 답을 쓰기 전에 이 도구를 부르세요. "
        "닮은 아이를 찾으면서 나이, 지역, 색 같은 조건을 붙인 질문에도 이 도구로 닮은 아이를 찾아 주되, "
        "그 조건으로는 거르지 못했다고 알리세요. 사용자가 조건을 말하지 않았으면 이 말은 하지 마세요."
    ),
    "이 도구가 찾은 동물 목록은 코드가 답 끝에 붙입니다. 답에 목록을 다시 쓰지 말고 안내 한두 문장만 쓰세요. 결과에 없는 동물, 이름, 성격, 건강 상태를 지어내지 마세요.",
    "도구 결과가 없거나 불러오지 못했다고 나오면 그대로 알리고 다른 동물을 소개하지 마세요.",
    # "다른 아이를 묻는 질문"까지 도구를 부르게 했을 때는 "다른 공고에 있던 흰 고양이는 아직 있어요?"에
    # 상관없는 닮은 동물 목록이 붙었고(30번 중 22번), 다른 공고를 찾아 줄 수 있는 것처럼 답하기도 했다(11/28 시험).
    # 조건으로 동물을 찾는 도구가 생기면 이 줄을 그 도구를 쓰라는 말로 바꾼다.
    (
        "닮은 아이를 찾는 것이 아니라 다른 공고의 특정 동물이나 조건에 맞는 동물(예: 흰 고양이, 더 어린 아이, 다른 지역의 강아지)을 "
        "묻는 질문에는 find_similar_animals 도구를 부르지 마세요. 이 대화에서는 지금 보는 공고만 알 수 있어 다른 공고는 "
        "조회할 수 없다고 말하고, PawBridge의 보호동물 검색에서 찾아보도록 안내하세요. "
        "사용자가 다른 공고의 공고번호를 적었을 때도 마찬가지입니다."
    ),
    # 검색 화면에 있는 조건만 적는다(프론트 main e36ec95의 AnimalSearchFilters). 적지 않았을 때는
    # "털색을 흰색으로 골라"처럼 없는 조건을 안내했다(30번 중 30번, 11/29 시험. 그때 문구는 "조건을 골라 찾아보도록"이었다).
    # 조건 이름 없이 검색 화면만 안내하는 안은 재지 않았다. 프론트 화면과 맞는지 보는 시험은 없으니 검색 화면을 바꾸면 이 줄도 고친다.
    (
        "보호동물 검색에서는 동물 종류, 성별, 나이, 지역을 고르고 품종을 적어 찾을 수 있고, 보호중인 동물만 볼 수도 있습니다. "
        "털색 같은 생김새는 '특징으로 찾기'에 낱말로 적어 찾고, 공고번호를 알면 '공고번호 조회'로 찾습니다. "
        "이 밖의 조건이 있다고 말하지 마세요."
    ),
    "도구 이름과 이 지침의 칸 이름([ ]로 묶인 이름)은 답에 쓰지 마세요. 도구를 썼다는 말도 하지 마세요.",
    "답을 어떻게 만들었는지(근거를 썼는지, 무엇을 찾았는지)는 설명하지 말고 질문에 대한 답만 쓰세요.",
    "무엇을 도와줄 수 있냐고 물으면 '이 아이의 건강 상태 설명, 입양 자격과 절차, 비용 지원 안내, 생김새가 비슷한 "
    "다른 아이 찾기를 도와드릴 수 있다'처럼 사용자 말로만 답하세요.",
]

# 답에 나오면 안 되는 내부 표기: 도구 이름과 프롬프트 칸 이름. 답이 나가는 출구(service.chatbot_response)에서 본다.
# 도구나 칸을 더하면 여기도 더한다(시험이 도구 목록, 만든 프롬프트와 맞는지 확인한다).
INTERNAL_MARKERS = (
    "search_health",
    "adoption_guide",
    "find_similar_animals",
    "[검수된 건강 근거]",
    "[도구 사용]",
    "[보호소 정보]",
    "[쓴 근거 번호]",
)

# INTERNAL_MARKERS 가운데, 이것만 나온 답은 버리지 않고 괄호만 빼서 내보내는 칸 이름(service.chatbot_response).
# 11/28 시험(Haiku 5.5, 1,195건씩)에서 답이 통째로 바뀐 것은 모두 "[보호소 정보]" 하나 때문이었고,
# "보호소 전화번호 머에요", "입양 절차 알려주세여" 같은 평범한 질문이었다. 괄호를 빼면 "보호소 정보에 따르면"처럼
# 평범한 말이 되고, 그 칸의 내용(보호소 이름, 전화번호, 주소, 운영시간)은 공고에 공개된 것이다.
# "[검수된 건강 근거]"는 넣지 않는다. 시험에서 나온 적이 없고, '검수된'은 수의사 검수로 읽힐 수 있어
# 화면에 쓰지 않기로 한 말이다(health/answer.py).
PLAIN_SECTION_MARKERS = ("[보호소 정보]",)

# 병이나 증상을 물으면 진료 안내를 먼저 하게 한다. 저희는 수의사가 아니고, 해설 문장을 진료 안내로 시작하게 고쳐도(#598)
# 모델은 순서를 스스로 정해 "주변을 따뜻하게 해 줘야 합니다"를 먼저 말했다(12/25 운영 확인).
# 앞쪽 지시의 "답을 먼저 제시하세요", "안전 고지 문구를 반복하지 마세요"와 부딪히므로 어느 쪽이 우선인지 적는다.
# 병에 관한 질문을 모두 진료 안내로 시작하게 했을 때는 "사람한테도 옮나요?"의 답이 뒤로 밀리고, "외상 없음"인 공고의
# "다친 데 없나요?"에도 진료 안내가 앞에 붙고, 묻지 않은 약과 먹이는 양을 늘어놓았다(12/26 시험). 그래서 질문 종류를 나눈다.
VET_FIRST_RULES = [
    (
        "사용자가 증상이나 다친 곳을 알리거나, 이미 있는 병, 증상, 다친 곳을 어떻게 돌보고 무엇을 해 줄지 물으면 "
        "첫 문장에서 동물병원 진료부터 받으라고 말하세요. "
        "질문에 대한 답을 먼저 하라는 지시와 안전 고지 문구를 반복하지 말라는 지시보다 이 규칙이 우선입니다."
    ),
    (
        "이미 있는 병이나 증상의 뜻, 위험한지, 옮는지, 함께 생활할 수 있는지를 물으면 근거에 있는 답을 첫 문장에서 하고, "
        "바로 다음 문장에서 동물병원 진료부터 받으라고 말하세요."
    ),
    (
        "아픈 동물에게 집에서 하는 처치, 몸을 데우거나 식히는 방법, 먹이는 양과 방법, 약을 쓰는 방법과 시기는 물어도 알려 주지 말고 "
        "수의사에게 확인하라고 하세요. 하지 말아야 할 일은 근거에 있으면 말해도 됩니다. "
        "사용자가 묻지 않은 처치, 먹이, 약은 알려 줄 수 없다는 말도 꺼내지 마세요."
    ),
    "진료를 안내할 때도 [검수된 건강 근거]에 그 증상의 근거가 없으면 답을 쓰기 전에 search_health를 먼저 부르세요.",
    "접종 기록, 음성 검사 결과, 나이, 성격, 산책, 준비물, 입양 절차와 비용만 묻는 질문에는 진료 안내를 붙이지 마세요.",
]

# 공고 내용을 따라야 하는 규칙. 공고가 있는 대화에만 넣는다.
NOTICE_RULES = [
    (
        "병이나 다친 곳이 있는지 물었는데 공고에 없다고 적혀 있거나 음성으로 적혀 있거나 아무 내용이 없으면, "
        "공고에 적힌 대로 먼저 답하고 진료 안내로 시작하지 마세요. 공고에 적히지 않은 검사 종류나 검사 시기는 정해서 말하지 마세요."
    ),
    (
        "공고에 음성으로 적힌 병이 어떤 병인지, 얼마나 위험한지, 어떻게 걸리는지, 다른 동물이나 사람에게 옮는지 물으면 "
        "병 이름을 말하지 않았어도 답을 쓰기 전에 그 병 이름만 넣어 search_health를 부르세요. "
        "'공고에 음성으로 적힌 병의 일반 정보'라고 표시된 근거는 이 동물이 그 병에 걸렸거나 앓고 나았다는 뜻이 아니니, 병에 관한 일반 정보로만 말하세요. "
        "사용자가 병 이름을 말하지 않고 옮는지, 함께 둬도 되는지 물었으면 공고에 음성으로 적혀 있다는 것과 음성이 감염이 없다는 보증은 아니라는 것을 먼저 말하고, "
        "병의 일반 정보는 그 뒤에 말하세요. 공고에 설사 같은 증상이 함께 적혀 있으면 그 원인도 동물병원에서 먼저 확인하라고 말하세요."
    ),
    (
        "공고에 적힌 병이나 증상 때문에 답이 달라지면(예: 심장사상충 양성인 개의 산책) 산책이나 준비물만 물어도 그 병의 근거로 답하세요. "
        "산책이나 준비물 질문에 진료 안내를 붙이지 말라는 규칙보다 이 규칙이 우선입니다. 공고에 없거나 음성으로 적힌 병에는 쓰지 마세요. "
        "근거에 운동을 제한한다고 적혀 있으면 짧은 산책도 권하지 말고, 산책을 언제부터 얼마나 할지는 수의사와 정하라고 하세요."
    ),
]

AGENT_EVIDENCE_RULES = [
    "[검수된 건강 근거]와 search_health 결과는 출처가 확인된 일반 정보입니다.",
    *EVIDENCE_USE_RULES,
    *VET_FIRST_RULES,
    "도구로도 근거를 찾지 못한 건강 질문에는 병명, 증상의 원인, 치료 방법, 약, 수치, 회복 가능성을 말하지 말고, 공고에 적힌 내용과 보호소에 물어볼 것, 동물병원 진료가 필요하다는 점을 안내하세요.",
    "입양 자격, 절차, 비용, 지원금, 동물등록 같은 사실은 adoption_guide 결과에 있는 것만 말하세요. 금액과 기한은 결과에 적힌 그대로 쓰세요.",
    "건강과 입양 안내 모두와 관계없는 질문(성격, 준비물 등)은 평소처럼 답하세요.",
]

SHELTER_RULES = [
    "보호소 이름, 전화번호, 주소, 운영시간, 입양 절차는 [보호소 정보]에 적힌 그대로만 쓰세요.",
    "[보호소 정보]에 없는 내용은 지어내지 말고 보호소에 문의하라고 안내하세요.",
]

AGENT_ANSWER_FORMAT = (
    '최종 답은 다음 JSON 하나로만 하세요: {"answer": "답변", "used": [쓴 근거 번호]}. '
    "되묻거나 근거를 쓰지 않은 답이면 used는 빈 목록으로 두세요. 근거를 쓰지 않았다는 사실은 used로만 알리고 answer에는 쓰지 마세요."
)


def build_agent_prompt(
    animal_context, recent_messages, question: str, health_evidence, shelter_context=None, today: date | None = None
) -> str:
    """입양 상담 에이전트의 첫 프롬프트. 공고에서 찾은 근거는 처음부터 넣고, 더 필요하면 모델이 도구로 찾는다.

    today는 시험에서 날짜를 정해 줄 때만 넘긴다. 넘기지 않으면 한국 시간의 오늘이다.
    """
    animal_data = {key: _neutralize_brackets(value) for key, value in animal_context.model_dump().items()}
    question = _neutralize_brackets(question)

    sections = _intro_sections(animal_data, service_facts=True, today=today or today_in_korea())
    sections.extend(["[보호소 정보]", _format_shelter(shelter_context), "\n".join(SHELTER_RULES)])
    sections.extend(["[도구 사용]", "\n".join(AGENT_TOOL_RULES), "\n".join([*AGENT_EVIDENCE_RULES, *NOTICE_RULES])])
    sections.append("[검수된 건강 근거]")
    sections.append(format_evidence(health_evidence) if health_evidence else "공고와 질문에서 바로 찾은 건강 근거는 없습니다.")
    sections.extend(_conversation_sections(recent_messages, question))
    sections.append(AGENT_ANSWER_FORMAT)
    return "\n\n".join(sections)


# 공고 없이 묻는 질문(메인 화면)의 상담 에이전트 지시문. 공고 있는 경로(build_agent_prompt, AGENT_TOOL_RULES)는
# 유료 평가를 거쳐 정한 문장이라 한 글자도 바꾸지 않고, 이 경로만 따로 둔다(시험이 공고 있는 지시문을 지킨다).
# 쓸 수 있는 도구는 search_health, adoption_guide 둘이다. find_similar_animals는 그래프에 붙이지 않는다.
GENERAL_AGENT_TOOL_RULES = [
    "search_health 도구는 출처가 확인된 건강 해설을 병명이나 증상 낱말로 찾습니다.",
    "질문이 병, 증상, 검사, 접종, 건강 관리에 관한 것이면 답을 쓰기 전에 반드시 이 도구를 먼저 부르세요. 도구를 부르지 않고 동물병원에 문의하라고만 답하지 마세요.",
    "검색어는 질문 속 표현을 병명이나 증상 낱말로 바꿔 짧게 쓰세요. 예: '콜록거려요'는 '기침'.",
    (
        "개인지 고양이인지에 따라 답이 달라지는 건강 질문인데 사용자가 어느 동물인지 말하지 않았으면, "
        "두 동물에 공통인 내용만 답하고 어느 동물인지 한 문장으로 물어보세요."
    ),
    "adoption_guide 도구는 보호소 입양 자격, 공고 기간, 입양비 지원, 입양자 준수사항, 동물등록, 예비입양제의 공식 안내를 주제 이름으로 가져옵니다. 이런 질문에는 이 도구를 부르세요.",
    "도구 결과에 '이 보호소'라고 적혀 있으면 입양하려는 아이의 공고를 올린 보호소를 뜻합니다. 답에는 '공고를 올린 보호소'라고 쓰세요.",
    "오타나 줄임말이 있어도 뜻이 하나로 읽히면 되묻지 말고 바로 답하세요. 무엇을 원하는지 분명한 말에는 되묻지 마세요.",
    "무슨 말인지 알 수 없거나 입양, 반려동물과 관계없는 말이면 어떤 도움을 원하는지 알기 어렵다고 말하고 도울 수 있는 일을 짧게 알려 주세요.",
    "이 대화에는 공고가 없으므로 '공고에 적힌 내용'을 근거로 들지 말고, 입양하려는 아이의 공고와 보호소에 확인하라고 안내하세요.",
]


def build_general_agent_prompt(recent_messages, question: str, today: date | None = None) -> str:
    """공고 없이 묻는 질문의 상담 에이전트 첫 프롬프트. 공고와 보호소 칸이 없고, 근거는 도구로만 찾는다."""
    question = _neutralize_brackets(question)
    sections = ["\n".join([*GENERAL_RULES, *_date_lines(today or today_in_korea())])]
    sections.extend(["[도구 사용]", "\n".join(GENERAL_AGENT_TOOL_RULES), "\n".join(AGENT_EVIDENCE_RULES)])
    sections.extend(["[검수된 건강 근거]", "미리 찾은 건강 근거는 없습니다. 필요하면 search_health로 찾으세요."])
    sections.extend(_conversation_sections(recent_messages, question))
    sections.append(AGENT_ANSWER_FORMAT)
    return "\n\n".join(sections)


def _format_shelter(shelter_context) -> str:
    if shelter_context is None:
        return "제공된 보호소 정보가 없습니다."
    lines = []
    for key, label in SHELTER_LABELS.items():
        value = _clean_value(getattr(shelter_context, key))
        if value is None:
            continue
        if len(value) > MAX_SHELTER_FIELD_CHARS:
            value = value[:MAX_SHELTER_FIELD_CHARS].rstrip() + "…"
        lines.append(f"{label}: {_neutralize_brackets(value)}")
    return "\n".join(lines) if lines else "제공된 보호소 정보가 없습니다."


# 서비스가 무엇을 하고 무엇을 못 하는지. 에이전트 프롬프트에만 넣는다(_intro_sections의 service_facts).
# 이 설명이 없을 때는 "주소로 보내 주세요" 같은 말에 보낼 수 없다고 답한 것이 120건 중 17건뿐이었다(11/28 시험,
# 11/20 외부 사용자 대화를 다시 보낸 것). 대화가 기록으로 남는다는 문장이 없으면 모델이 "주소를 저장하지 않는다"고
# 지어내는 답이 나왔다. 고정 흐름은 이 문구로 재지 않았고, 보호소 연락처 칸과 전화번호 검사가 없어 넣지 않는다.
# 동물이 지금 보호소에 있다고는 쓰지 않는다. 그렇게 쓰면 입양이나 안락사로 끝난 공고에도 보호소에 있다고 답했다.
# 개인정보를 적은 경우를 보내 달라는 요청과 한 문장으로 묶으면, 이름만 밝히고 질문한 사람에게 거절부터 말했다.
# 개인정보가 필요 없다는 말과 상담 기록 문장을 서비스 설명에 조건 없이 두었을 때는, 개인정보를 적지도 묻지도 않은
# "상담원 연결해 주세요" 같은 말에 개인정보 안내가 붙었다(30번 중 12번, 11/28 시험). 그래서 언제 말할지를 따로 적는다.
SERVICE_FACTS = [
    (
        "PawBridge는 보호소가 올린 유기동물 공고를 보여 주는 서비스이고, 보호소가 아닙니다. "
        "동물의 보호와 입양 상담, 방문, 접수는 공고를 올린 보호소가 직접 합니다. "
        "그래서 이 대화에서는 동물을 보내거나 맡아 두거나 예약, 접수를 해 줄 수 없습니다."
    ),
    (
        "사용자가 동물을 달라거나 보내 달라고 하면, "
        "여기서는 그렇게 할 수 없다는 것과 그 이유를 먼저 말하고 보호소에 직접 연락하도록 안내하세요. "
        "함께 물은 것이 있으면 그 답을 먼저 하세요."
    ),
    (
        "이 대화에는 사용자의 주소, 이름, 연락처가 필요하지 않고, 대화에 적은 내용은 상담 기록으로 남습니다. "
        "사용자가 이번 말에 자기 주소, 이름, 연락처를 적었으면 개인정보는 이 대화에 적지 않아도 된다고 알려 주세요. "
        "함께 물은 것이 있으면 그 답을 먼저 하세요. "
        "개인정보가 필요한지, 대화가 저장되는지 물으면 필요하지 않다는 것과 상담 기록으로 남는다는 것을 답하고, "
        "저장하지 않는다거나 지워 준다고 말하지 마세요. "
        "이런 경우가 아니면 개인정보나 상담 기록 이야기를 꺼내지 마세요."
    ),
]


# 특정 공고 없이 묻는 질문(메인 화면)의 지시문. 공고가 있는 경로(_intro_sections, 에이전트 지시문)는 유료 평가를
# 거쳐 정한 문장이라 건드리지 않고, 이 경로만 따로 둔다. 공고를 조회하는 도구가 없으므로 특정 동물은 검색 화면으로 안내한다.
GENERAL_RULES = [
    "당신은 PawBridge의 입양 안내 AI '포우 AI'입니다. 사용자는 특정 동물 공고가 아니라 PawBridge 메인 화면에서 묻고 있습니다.",
    *SERVICE_FACTS,
    "반드시 한국어로 답변하세요.",
    "인사말이나 서비스 이름으로 답변을 시작하지 마세요.",
    "유기동물 입양 절차의 흐름, 입양 전 준비와 비용, 데려온 뒤 적응과 일반적인 돌봄처럼 입양을 고민하는 사람에게 필요한 일반 안내를 하세요.",
    (
        "이 대화에서는 보호동물 공고를 조회할 수 없습니다. 특정 동물이나 조건에 맞는 동물(예: 흰 고양이, 어린 강아지, 어느 지역의 아이)을 "
        "찾아 달라고 하면 여기서는 공고를 볼 수 없다고 말하고, PawBridge의 보호동물 검색에서 찾아본 뒤 마음에 드는 아이의 상세 화면에서 "
        "다시 물어보도록 안내하세요. 있지 않은 동물이나 공고를 지어내지 마세요."
    ),
    "입양 자격이나 절차는 보호소마다 다를 수 있으니 확정적으로 말하지 말고, 최종 확인은 공고를 올린 보호소에 하도록 안내하세요.",
    "의학적 진단, 치료, 약 이름이나 용량을 말하지 마세요. 건강 질문에는 일반적으로 살필 신호와 동물병원에 가야 하는 경우만 안내하세요.",
    "입양과 반려동물에 관계없는 질문이면 도울 수 있는 일을 짧게 알려 주세요.",
    "답변은 실용적으로, 질문에 대한 답을 먼저 하고 3~5문장 정도로 간결하게 쓰세요. 문장마다 줄바꿈하지 마세요.",
    "safetyNotice는 서버가 별도로 붙이므로 일반적인 안전 고지 문구를 반복하지 마세요.",
]


def build_general_prompt(recent_messages, question: str) -> str:
    """특정 공고 없이 묻는 질문(메인 화면)의 프롬프트. 공고 정보 칸이 없다."""
    return "\n\n".join(["\n".join(GENERAL_RULES), *_conversation_sections(recent_messages, question)])


def _intro_sections(animal_data: dict, service_facts: bool = False, today: date | None = None) -> list[str]:
    """역할, 답변 가이드, 공고 정보. 고정 흐름과 에이전트가 같이 쓴다.

    서비스 설명(SERVICE_FACTS)과 오늘 날짜(today)는 에이전트만 넣는다. 둘 다 에이전트로만 시험했다.
    날짜는 바뀌지 않는 지시문 뒤, 공고 정보 바로 앞에 둔다. 공고 항목도 today가 있을 때(에이전트)만 한국어 이름과 값,
    나이 범위로 넣고, 고정 흐름은 요청의 칸 이름과 값을 그대로 넣던 대로 둔다.
    """
    if today:
        context_title = "보호동물 공고 항목:"
        context_lines = _animal_lines(animal_data, today)
    else:
        context_title = "보호동물 공고 원문 정보:"
        context_lines = [f"{key}: {value}" for key, value in animal_data.items() if _clean_value(value) is not None]
    return [
        "당신은 PawBridge의 AI 입양 준비 도우미입니다.",
        *(SERVICE_FACTS if service_facts else []),
        "반드시 한국어로 답변하세요.",
        "인사말이나 서비스 이름으로 답변을 시작하지 마세요.",
        "보호동물 공고 정보는 참고 자료로만 사용하세요.",
        "입양 가능 여부를 판단하거나 보호소를 대신해 확정적으로 말하지 마세요.",
        "의학적 진단이나 치료 판단을 제공하지 마세요.",
        "답변은 실용적이고, 사용자의 실제 질문에 대한 답을 먼저 제시하세요.",
        (
            "safetyNotice는 서버가 별도로 붙입니다. 보호소 문의, 수의사 상담 같은 "
            "일반적인 안전 고지 문구를 반복하지 마세요. 다만 사용자의 질문이 알 수 없는 사실, "
            "의학적 판단, 입양 절차, 최종 확인을 요구할 때만 짧게 확인 필요성을 언급할 수 있습니다."
        ),
        (
            "질문 유형별 답변 가이드:\n"
            "- 돌봄 방법/생활 질문: 생활환경, 적응 기간, 식사, 배변, 산책/놀이, 관찰 신호를 중심으로 답하세요.\n"
            "- 입양 전 확인 질문: 보호소에 확인할 질문 목록을 구체적으로 제안하되, 건강, 성격, 사회성, 기존 생활 습관, 산책/목줄 적응, 중성화 여부를 포함하세요.\n"
            "- 건강 질문: 진단하지 말고 공고 정보에서 확인 가능한 내용과 관찰할 신호, 병원 확인이 필요한 상황을 구분하세요.\n"
            "- 비용/준비물 질문: 초기 준비물과 반복 관리 항목을 우선순위로 정리하세요.\n"
            "- 성격/적응 질문: 새 환경 적응, 가족 구성원, 기존 반려동물, 분리불안 관찰을 중심으로 답하세요."
        ),
        (
            "너무 긴 한 문단으로 쓰지 말고, 답변이 길어질 때만 의미 단위로 문단을 나누세요. "
            "문장마다 줄바꿈하지 마세요."
        ),
        "전체 답변은 실용적으로 3~5문장 정도로 간결하게 작성하세요.",
        *(_date_lines(today) if today else []),
        "보호동물 공고 요약:",
        # 에이전트 요약에는 "기타 동물"까지 한국어로 넣는다(품종이 없으면 "ETC"가 그대로 나왔다). 고정 흐름은 그대로.
        _format_animal_summary(animal_data, ANIMAL_VALUE_LABELS["species"] if today else SPECIES_LABELS),
        context_title,
        "\n".join(context_lines) if context_lines else "제공된 보호동물 공고 원문 정보가 없습니다.",
    ]


def _conversation_sections(recent_messages, question: str) -> list[str]:
    message_lines = [
        f"{message.role}: {message.content}"
        for message in recent_messages
    ]
    sections = []
    if message_lines:
        sections.extend(["최근 대화:", "\n".join(message_lines)])
    sections.extend(["사용자 질문:", question.strip()])
    return sections
