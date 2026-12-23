"""공고 글에서 찾은 건강 낱말이 병, 음성, 접종, 없음 가운데 무엇을 뜻하는지 읽는다.

무엇이라고 읽었는지와 함께, 그렇게 읽은 근거('양성', '(-)', '접종')까지 포함한 자리를 돌려준다.
화면에 보여 줄 글자를 그 자리에서 잘라야 읽은 뜻과 보이는 글자가 어긋나지 않는다.

뜻이 둘로 읽히면('피부병/외상없음') 병이나 상태를 숨기지 않는 쪽으로 읽는다.
"""

import re
from dataclasses import dataclass
from typing import NamedTuple

# 낱말 뒤에서 문맥을 읽는 범위. 쉼표, 마침표 같은 구분자가 나오면 거기서 멈춘다.
CONTEXT_WINDOW = 14
# '1차 음성, 2차 양성'은 한 검사의 이어진 결과라 끊지 않는다.
SEPARATORS = re.compile(r"[,./;\n·](?!\s*(?:\d차|재검사?)\s*(?:검사\s*)?(?:양성|음성|\())")

NEGATIVE_WORDS = re.compile(r"음성|[(\[]\s*-\s*[)\]]|negative")
POSITIVE_RESULT = re.compile(r"양성|[(\[]\s*\+\s*[)\]]|positive")
POSITIVE_WORDS = re.compile(POSITIVE_RESULT.pattern + r"|감염|확진|의심|증상|소견")
# '파보+,홍역-', '범백 -, 백혈병 -'처럼 결과로 적은 기호. '사상충-양성', '파보+코로나 음성'의 기호는 잇는 표시다.
SIGN = re.compile(r"([-+])(?![0-9a-z가-힣])|\s*:?\s*([-+])(?=\s*(?:$|[,/;\n·)]))")
# 앞 결과와 뒤 결과 사이에 이런 말만 있으면 한 검사의 이어진 결과다. 다른 말이 끼면 다른 검사의 결과다.
SAME_TEST_GAP = re.compile(
    r"(?:\d차|재검사?|검사|결과|여부|반응|판정|이후|후|치료|완료|에서|였다가|이었다가|였으나|이었으나|전환|최종|->|→|[\s,~:])*\Z"
)
# 쉼표로 끊긴 결과는 다시 검사했다는 말이 있을 때만 이어진 결과로 본다.
TESTED_AGAIN = re.compile(r"\d차|재검|치료|후|최종")
# 모를 때 병을 숨기지 않는다. 그래서 두 방향을 다르게 본다.
# - 뒤에 나온 음성은 결과가 나왔다는 말로 끝날 때만 따른다('음성 확인 예정', '음성 시 퇴원'은 따르지 않는다).
# - 뒤에 나온 양성은 아직이라는 말이 없으면 따른다('2차 양성으로 치료중').
SETTLED_END = re.compile(
    r"\s*(?:(?:으?로|판정|전환|확인|나옴|나왔음|완료|입니다|임|됨)\s*)*+(?:$|[,./;·\n)\]]|\d차|(?:이?었)?다가|에서|→|->)"
)
NOT_YET = re.compile(
    r"\s*(?:(?:판정|전환|확인|결과|반응|으로)\s*)*+"
    r"(?:예정|필요|목표|가능|여부|시(?![가-힣])|이?면|[되될돼]|나오|나올|나와야|안\s?[나됨]|아님|아니|전까지|의심\s?시)"
)
# 결과가 아닌 말. '감염 검사 양성', '의심되어 검사했으나 음성'은 뒤의 결과가 처음 나온 결과다.
NOT_A_RESULT = re.compile(r"감염|의심|증상|소견")
# 이어진 결과를 찾는 범위
RESULTS_WINDOW = 40

# 예방약, 바르는 예방 처치도 접종처럼 "병이 있다"는 뜻이 아니다.
PREVENTION_WORDS = re.compile(r"예방주사|예방약|(?<!연고 )(?<!연고)도포")
VACCINE_WORDS = re.compile(r"접종|백신|" + PREVENTION_WORDS.pattern)
# '접종 안함', '미접종', '접종 예정'은 접종 기록이 아니다.
NOT_VACCINATED = re.compile(
    r"\s*(?:이력|기록|완료|여부|전혀|은|는|이|을|도|\s)*(?:안\s?(?:[함됨했된]|되[어었])|미완료|미실시|못\s?[함한]|하지\s?않|없[음슴다고]|않"
    r"|예정|필요|미상|불명|\(?\s*x(?=\s*(?:$|[,/)])))"
)
# 병 이름이면서 백신 이름인 낱말. 피부병 같은 다른 낱말은 옆에 '접종'이 있어도 접종 기록으로 읽지 않는다.
VACCINE_NAMES = re.compile(
    r"종합[&+]|dhpp|fvrcp|광견|공수병|rabies|켄넬코프|코로나|ccv|홍역|디스템퍼|distemper|cdv|파보|parvo|cpv"
    r"|범백|panleuk|fpv|허피스|헤르페스|herpes|칼리시|비기관염|백혈병|felv|사상충|사상춤|사사충|heartworm"
)
TEST_NAMES = re.compile(VACCINE_NAMES.pattern + r"|키트|지알디아|자이아디아|지아디아|giardia|fiv|에이즈|면역결핍")
# 낱말 뒤에 이런 말이 있으면 백신이 아니라 병 이야기다.
DISEASE_SIGNS = re.compile(
    r"치료|투약|복용|약\s?먹|관리|완화|완치|회복|진단|발병|걸[렸림려]|앓|이겨|생존|보균|증세|격리|있[음는고으어]|심[함하한]|후유증"
)
HEARTWORM = re.compile(r"사상충|사상춤|사사충|heartworm")
# '치료제', '치료 완료'는 지금 치료받는다는 말이 아니다.
UNDER_TREATMENT = re.compile(r"\s*치료(?!\s*(?:제|약|완료|후|끝|됨|받))")
FINDING_STARTS = re.compile(r"(?:^|[,./\-\n])\s*$")
# 이런 말이 있는 공고의 '심장사상충'은 예방약이나 검사 이름일 수 있다.
PREVENTION_OR_TEST = re.compile(r"접종|백신|예방|구충|검사|키트|음성|도포")
# '광견병 완료', '코로나 1차', '켄넬코프 (2회)', 'DHPPL 2차까지 완료'
DOSE_DONE = re.compile(
    r"\s*(?:(?:\d[차회]\s*(?:까지\s*)?)?(?:완료|맞[음춤])|(?:\d[차회]|\(\s*\d[차회]\s*\))(?=\s*(?:$|[,/)])))"
)

_ABOUT = r"(?:은|는|이|가|도|전혀|특이|이상|문제|의심|증상|소견|감염|이력|흔적|징후|된|적|되지|하지|보이지|발견|관찰|확인|\s)*"
# 공고에서 낱말이 가리키는 상태가 없다는 말
ABSENT = re.compile(
    rf"\s*(?:양성|확진)\s*(?:반응\s*)?(?:없[음슴다고]|아님)"
    rf"|{_ABOUT}(?:없(?:음|슴|다|고|이|는|으[나며니])|아님|안\s?[함됨]"
    r"|무(?=$|[\s,./;·)])|[x×](?=$|[\s,./;·)])(?!\s*(?:레이|선|ray))|\(\s*(?:x|×|무|없음)\s*\)|(?:정상|양호|좋음)(?=\s*(?:$|[,./;\n·)])))"
    r"|\s*\S{0,2}이상 ?없"
    rf"|{_ABOUT}(?:되지|하지|보이지)\s*않(?:음|고|은|아서|습)"
    # '다친 곳 없음'. '상처 부위 양호'는 상처가 있다는 말이라 '없다'와 '보이지 않다'만 본다.
    r"|\s*(?:곳|데|부위)(?:은|는|이|도|전혀|특별히|별로|하나|[:\s])*(?:없[음슴다고이는어]|안\s?보임|보이지\s*않|x(?=$|[\s,./;·)]))"
)
# '외상 및 질병 없음'처럼 앞말까지 함께 없다는 말. 쉼표와 빗금은 '노령견, 질병 없음'처럼 항목을 나눌 때도 써서 뺀다.
ABSENT_WITH_ANYTHING = re.compile(
    r"\s*(?:및|와|과|이나|또는)\s*(?:기타\s*)?(?:질병|질환|이상|특이사항|부상)\s*(?:은|는|이|도)?\s*없[음슴다고]"
)
# 챗봇 질문에서는 바로 붙은 말만 본다. '피부병 없는 건가요?', '이상 없나요?'는 없다는 말이 아니다.
QUESTION_ABSENT = re.compile(r"없음|없슴|없다|없고|아님|이상 ?없(?!나|는|을|어)")
QUESTION_ABSENT_WINDOW = 4
# 나이는 없다고 할 수 없는 말이라 '노령견 및 특이사항 없음'에서 함께 부정하지 않는다.
AGE_WORDS = re.compile(r"노령|노견|노묘|고령|나이|시니어|senior")
# 검사했다는 말만 있고 결과가 없는 것
UNKNOWN_RESULT = re.compile(r"\s*(?:키트\s*)?(?:감염\s*)?(?:검사|여부)")
UNKNOWN_CONDITION = re.compile(r"\s*(?:감염\s*)?여부")
# 항체는 접종이나 지나간 감염으로도 생겨 지금 병이 있는지 말해 주지 않는다. FIV 키트는 항체를 재는 검사라 뺀다.
ANTIBODY_RESULT = re.compile(r"항체\s*(?:검사\s*)?(?:결과\s*)?(?:양성|음성|\([-+]\))")
ANTIBODY_TESTS = re.compile(r"fiv|에이즈|면역결핍")

# 나열된 낱말이 결과 하나를 함께 쓰는 경우('파보, 코로나 음성', '파보키트 음성')의 간격
RESULT_LIST_GAP = re.compile(r"(?:[\s,&+/·]{0,3}|\s?(?:및|와|과)\s?)\Z")
ABSENT_LIST_GAP = re.compile(r"\s?(?:&|및|와|과)\s?\Z")
# '구토, 설사 없음'은 풀이가 같은 증상을 함께 부정한다. 앞말이 병이면('피부병, 가려움 없음') 증상만 없다는 말이다.
SYMPTOMS = re.compile(r"구토|토함|설사|혈변|콧물|눈곱|재채기|기침|발작|경련")
# 접종 나열의 간격. '종합백신 1차, 허피스'처럼 차수로 끝난 뒤의 이름은 이어받지 않는다('1차: 허피스'는 이어받는다).
VACCINE_LIST_GAP = re.compile(r"(?:[ \t,/·&+:(]|및|와|과|종합|접종|백신|\d차\s*:)*\Z")
VACCINE_RECORDS_GAP = re.compile(r"(?:[ \t,/·&+:(]|및|와|과|종합|접종|백신|\d차)*\Z")
VACCINE_LIST_BACK_GAP = re.compile(r"(?:[ \t,/·&+]|및|와|과|\d차)*\Z")
# 이름 뒤에 차수, 날짜, '맞음' 같은 말만 있고 나열이 끝나거나 다음 백신 이름이 와야 접종 나열이다.
# 다른 말이 있으면('허피스 약먹는중') 병 이야기다. 되풀이된 글에서 느려지지 않게 되돌아가지 않는 묶음(`*+`)을 쓴다.
VACCINE_LIST_TAIL = re.compile(
    r"(?:[ \t()&+~'’\d년월일차회각씩등-]|[./](?=\d)"
    r"|추가|까지|모두|완료|접종|백신|예방|주사|실시|맞(?:[음춤힘]|았음|혔음)|예정|필요|완|및|와|과)*+"
    rf"(?:$|[,/·;.\n]|{VACCINE_NAMES.pattern})"
)
DOSE_IN_PARENTHESES = re.compile(r"\s?\(\s*\d[차회]\s*\)")
# 백신 이름과 뒤의 '접종 예정', '미접종' 사이에 다른 접종 이야기가 있으면 그 뒷말은 앞 백신의 것이 아니다.
# 예: '종합백신 1차 2차 접종 예정', '종합백신 1차 맞음 2차 접종 예정', '종합백신 1차 광견병 미접종'
OTHER_VACCINATION = re.compile(rf"\d[차회].*\d[차회]|\d[./]\d|완료|맞[음춤힘았혔]|실시|{VACCINE_NAMES.pattern}")
OWN_DOSE = re.compile(r"\s*(?:\(\s*\d[차회]\s*\)|\d[차회])")
ONLY_VACCINE = re.compile(r"광견|공수병|rabies")
COMBINED_VACCINE = re.compile(r"백신|dhpp|fvrcp|접종")
# '예방접종 광견병', '예방주사: 켄넬코프'처럼 접종 낱말 바로 뒤에 온 이름. '접종 완료 범백', '접종해도 파보'의 이름은 병이다.
VACCINE_RIGHT_BEFORE = re.compile(rf"(?:{VACCINE_WORDS.pattern})(?:[\s:]|종합)*\Z")
PREVENTION_RIGHT_BEFORE = re.compile(rf"(?:{PREVENTION_WORDS.pattern})(?:[\s:])*\Z")
VACCINE_LIST_OPENING = re.compile(r"(접종|백신|예방주사|예방약|도포)[^,./()\n]{0,8}$")
# 괄호를 이보다 깊게 겹쳐 쓴 공고는 보지 않는다.
MAX_PARENTHESES = 3


class Reading(NamedTuple):
    """vaccination, negative, positive, absent(없다), unknown(검사했다는 말만 있다), unvaccinated(접종하지 않았다),
    모르면 None. start와 end는 그렇게 읽은 근거까지 포함한 자리다."""

    context: str | None
    start: int
    end: int


@dataclass
class Hit:
    """글 안에서 찾은 낱말 한 자리와 그 뜻."""

    start: int
    end: int
    alias: str
    reading: Reading
    entry_ids: frozenset[str]

    @property
    def context(self) -> str | None:
        return self.reading.context


def read_context(text: str, start: int, end: int, limit: int | None = None, in_notice: bool = True) -> Reading:
    """낱말이 나온 자리의 뜻을 읽는다.

    limit은 다음 낱말이 시작하는 자리다. '심장사상충 양성 파보 음성'처럼 띄어쓰기로만 나열되면
    뒤 낱말의 결과('음성')를 앞 낱말의 것으로 읽지 않도록 거기서 창을 끊는다.
    """
    term = text[start:end]
    clause = SEPARATORS.split(text[end:end + CONTEXT_WINDOW])[0]
    after = clause if limit is None else clause[:max(limit - end, 0)]
    if VACCINE_WORDS.search(term):
        return _vaccine_record(text, start, end, clause, in_notice)

    # 상태가 없다는 말은 바로 이어질 때만 그 낱말의 것이다. '허피스로 기력이 없고'의 '없고'는 기력에 대한 말이다.
    if in_notice:
        absent = ABSENT.match(after)
        if absent:
            return Reading("absent", start, end + absent.end())
        if ABSENT_WITH_ANYTHING.match(text, end) and not AGE_WORDS.search(term):
            return Reading("absent", start, end)
    elif _denied_in_question(after):
        return Reading("absent", start, end)
    antibody = ANTIBODY_RESULT.search(after) if in_notice and not ANTIBODY_TESTS.search(term) else None
    if antibody:
        # 자리가 어긋나지 않게 같은 길이의 빈칸으로 지운다.
        after = after[:antibody.start()] + " " * len(antibody.group()) + after[antibody.end():]
        if not (NEGATIVE_WORDS.search(after) or POSITIVE_WORDS.search(after)):
            return Reading("unknown", start, end + antibody.end())

    is_vaccine_name = VACCINE_NAMES.search(term) is not None
    # 접종 낱말은 다음 낱말까지 포함해 읽는다('광견병 종합백신 접종'의 '광견병'은 접종 기록이다).
    vaccine = (VACCINE_WORDS if is_vaccine_name else PREVENTION_WORDS).search(clause)
    if vaccine and DISEASE_SIGNS.search(clause[:vaccine.start()]):
        vaccine = None
    negative = NEGATIVE_WORDS.search(after)
    positive = POSITIVE_WORDS.search(after)
    # 같은 창에 여러 낱말이 있으면 용어에 가장 가까운 것을 따른다.
    candidates = ((vaccine, "vaccination"), (negative, "negative"), (positive, "positive"))
    found = [(match.start(), name, match) for match, name in candidates if match]
    if found:
        _, name, match = min(found, key=lambda item: item[0])
        if name == "vaccination":
            return _vaccine_record(text, start, end, clause, in_notice)
        rest = text[end:limit]
        if antibody:
            rest = ANTIBODY_RESULT.sub(lambda found: " " * len(found.group()), rest)
        return _latest_result(rest, name, match, start, end)

    sign = SIGN.match(text, end) if TEST_NAMES.search(term) else None
    # '파보- 치료중'의 빼기는 음성이 아니라 잇는 표시일 수 있다.
    if sign and ("+" in sign.group() or not DISEASE_SIGNS.search(after)):
        return Reading("positive" if "+" in sign.group() else "negative", start, sign.end())

    if DISEASE_SIGNS.search(after):
        return Reading(None, start, end)
    if is_vaccine_name:
        around = _vaccine_parentheses(text, start)
        if around:
            return Reading("vaccination", *around)
        done = DOSE_DONE.match(clause)
        if done:
            return Reading("vaccination", start, end + done.end())
    # 앞의 접종 낱말('예방접종 광견병')은 쉼표 같은 구분자로 끊기지 않았을 때만 따른다.
    before = SEPARATORS.split(text[max(0, start - 6):start])[-1]
    leading = (VACCINE_RIGHT_BEFORE if is_vaccine_name else PREVENTION_RIGHT_BEFORE).search(before)
    if leading:
        return Reading("vaccination", start - len(before) + leading.start(), end)
    return Reading(None, start, end)


def _denied_in_question(after: str) -> bool:
    positive = POSITIVE_WORDS.search(after)
    return bool(
        QUESTION_ABSENT.search(after[:QUESTION_ABSENT_WINDOW])
        or (positive and QUESTION_ABSENT.match(after[positive.end():].lstrip()))
    )


def _latest_result(rest: str, name: str, match: re.Match[str], start: int, end: int) -> Reading:
    """'1차 음성 2차 양성', '감염 검사 음성'처럼 한 검사의 결과가 이어지면 마지막 결과를 따른다."""
    results = sorted(
        (found.start(), found.end(), context)
        for words, context in ((NEGATIVE_WORDS, "negative"), (POSITIVE_RESULT, "positive"))
        for found in words.finditer(rest, match.end(), RESULTS_WINDOW)
    )
    previous = last = match.end()
    is_result = not NOT_A_RESULT.fullmatch(match.group())
    for result_start, result_end, context in results:
        gap = rest[previous:result_start]
        tested = TESTED_AGAIN.search(gap) or (not is_result and "검사" in gap)
        if not SAME_TEST_GAP.match(gap) or (re.search(r"[,\n]", gap) and not tested):
            break
        previous = result_end
        settled = SETTLED_END.match(rest, result_end)
        if settled or ((context == "positive" or not is_result) and not NOT_YET.match(rest, result_end)):
            last, name, is_result = result_end, context, True
    return Reading(name, start, end + last)


def _vaccine_record(text: str, start: int, end: int, clause: str, in_notice: bool) -> Reading:
    """접종 낱말이 있는 자리가 접종한 기록인지, 하지 않았다는 말인지 본다."""
    # 낱말 자신에 '접종'이 있으면 그 뒤를, 백신 이름이면 뒤에 오는 '접종'의 뒤를 읽는다.
    own = text.find("접종", start, end)
    # '종합백신 1차 완료 2차 접종 예정'은 앞의 '완료'에서 끝난 기록이다.
    word = None if own >= 0 else DOSE_DONE.match(clause) or VACCINE_WORDS.search(clause)
    word_start = own if own >= 0 else end + word.start() if word else start
    word_end = end + word.end() if word else end
    if in_notice:
        denied = NOT_VACCINATED.match(text[word_end:word_end + CONTEXT_WINDOW])
        if denied or text[max(0, word_start - 1):word_start] == "미":
            if own < 0 and OTHER_VACCINATION.search(text[end:word_start]):
                dose = OWN_DOSE.match(text, end)
                return Reading("vaccination", start, dose.end() if dose else end)
            return Reading("unvaccinated", start, word_end + (denied.end() if denied else 0))
    around = _vaccine_parentheses(text, start)
    if around:
        return Reading("vaccination", *around)
    return Reading("vaccination", start, word_end)


def _vaccine_parentheses(text: str, position: int) -> tuple[int, int] | None:
    """'접종(종합백신/코로나장염/광견병)'처럼 접종 괄호 안에 있으면 '접종'부터 닫는 괄호까지의 자리."""
    closed, seen = 0, 0
    for open_index in range(position - 1, -1, -1):
        if text[open_index] == ")":
            closed += 1
        elif text[open_index] == "(" and closed:
            closed -= 1
        elif text[open_index] == "(":
            opening = VACCINE_LIST_OPENING.search(text[max(0, open_index - 14):open_index])
            if opening and not DISEASE_SIGNS.search(opening.group()):
                close_index = closing_parenthesis(text, open_index)
                # 닫는 괄호가 없으면 낱말마다 자기 자리까지만 본다.
                last = close_index + 1 if close_index < len(text) else position + 1
                return open_index - len(opening.group()), last
            seen += 1
            if seen == MAX_PARENTHESES:
                return None
    return None


def closing_parenthesis(text: str, open_index: int) -> int:
    """짝이 맞는 닫는 괄호 자리. 없으면 글 길이."""
    depth = 0
    for index in range(open_index, len(text)):
        depth += {"(": 1, ")": -1}.get(text[index], 0)
        if depth == 0:
            return index
    return len(text)


def read_together(text: str, hits: list[Hit], in_notice: bool) -> None:
    """나열된 낱말이 결과나 접종 표기를 함께 쓰는 것을 읽어 hits의 뜻을 채운다."""
    for current, following in reversed(list(zip(hits, hits[1:]))):
        _share_result(text, current, following, in_notice)
        _share_vaccine_after(text, current, following)
    for previous, current in zip(hits, hits[1:]):
        _share_vaccine_before(text, previous, current)
    if in_notice:
        for hit in hits:
            _mark_unknown_result(text, hit)
            _read_heartworm_without_result(text, hit)


def _read_heartworm_without_result(text: str, hit: Hit) -> None:
    """'심장사상충 치료'와 소견만 적은 '빨간목줄/심장사상충'은 양성이라는 말이 없어도 감염됐다는 뜻이다."""
    if hit.context is not None or not HEARTWORM.search(hit.alias):
        return
    treated = UNDER_TREATMENT.match(text, hit.end)
    if treated:
        hit.reading = Reading("positive", hit.start, treated.end())
    elif (
        not text[hit.end:].strip(" .\n")
        and FINDING_STARTS.search(text[:hit.start])
        and not PREVENTION_OR_TEST.search(text)
    ):
        hit.reading = Reading("positive", hit.start, hit.end)


def _share_result(text: str, current: Hit, following: Hit, in_notice: bool) -> None:
    if current.context is not None:
        return
    gap = text[current.end:following.start]
    if following.context in {"negative", "positive"}:
        # '유선종양, 심장사상충 음성'처럼 검사 이름이 아닌 것은 이어받지 않는다.
        shared = TEST_NAMES.search(current.alias) and TEST_NAMES.search(following.alias) and RESULT_LIST_GAP.match(gap)
    elif following.context == "absent" and in_notice:
        both_symptoms = SYMPTOMS.search(current.alias) and SYMPTOMS.search(following.alias)
        same_note = both_symptoms and current.entry_ids & following.entry_ids
        shared = (ABSENT_LIST_GAP.match(gap) and not AGE_WORDS.search(current.alias)) or (
            same_note and RESULT_LIST_GAP.match(gap)
        )
    else:
        return
    if shared:
        current.reading = Reading(following.context, current.start, following.reading.end)


def _share_vaccine_after(text: str, current: Hit, following: Hit) -> None:
    """'켄넬코프, 코로나 접종'의 켄넬코프. '켄넬코프, 종합백신 접종'의 켄넬코프는 병 이야기일 수 있어 그대로 둔다."""
    if current.context is not None or following.context != "vaccination" or not VACCINE_NAMES.search(current.alias):
        return
    gap = text[current.end:following.start]
    if not VACCINE_LIST_BACK_GAP.match(gap) or DISEASE_SIGNS.search(gap):
        return
    # 광견병은 백신으로만 적으므로 '광견병, 종합백신 완료'처럼 쉼표가 있어도 접종 나열이다.
    if COMBINED_VACCINE.search(following.alias) and re.search(r"[,/·]", gap) and not ONLY_VACCINE.search(current.alias):
        return
    current.reading = Reading("vaccination", current.start, following.reading.end)


def _share_vaccine_before(text: str, previous: Hit, current: Hit) -> None:
    """'접종: 종합백신, 켄넬코프'의 켄넬코프. '접종완료, 허피스'처럼 접종 이야기가 끝난 뒤의 이름은 병으로 둔다."""
    if previous.context != "vaccination" or not (
        VACCINE_NAMES.search(current.alias) or VACCINE_WORDS.search(current.alias)
    ):
        return
    gap = text[previous.end:current.start]
    if "완료" in previous.alias:
        return
    if current.context == "vaccination":
        if VACCINE_RECORDS_GAP.match(gap):
            current.reading = current.reading._replace(start=min(previous.reading.start, current.reading.start))
        return
    if current.context is not None or not VACCINE_LIST_GAP.match(gap):
        return
    if VACCINE_LIST_TAIL.match(text, current.end) or ONLY_VACCINE.search(current.alias):
        end = current.end
        dose = DOSE_IN_PARENTHESES.match(text, end)
        current.reading = Reading("vaccination", previous.reading.start, dose.end() if dose else end)


def _mark_unknown_result(text: str, hit: Hit) -> None:
    """공고의 '범백 검사 예정', '사상충 감염여부 확인필요'는 병이 있다는 말이 아니다."""
    own = text[hit.end:hit.reading.end]
    if DISEASE_SIGNS.search(SEPARATORS.split(text[hit.end:hit.end + CONTEXT_WINDOW])[0]):
        return
    if not (UNKNOWN_RESULT if TEST_NAMES.search(hit.alias) else UNKNOWN_CONDITION).match(text, hit.end):
        return
    if hit.context is None or (hit.context == "positive" and own.strip() == "감염"):
        hit.reading = Reading("unknown", hit.start, hit.end)
