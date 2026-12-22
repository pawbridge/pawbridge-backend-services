"""공고 글에서 찾은 건강 낱말이 병, 음성, 접종, 없음 가운데 무엇을 뜻하는지 읽는다.

무엇이라고 읽었는지와 함께, 그렇게 읽은 근거('양성', '(-)', '접종')까지 포함한 자리를 돌려준다.
화면에 보여 줄 글자를 그 자리에서 잘라야 읽은 뜻과 보이는 글자가 어긋나지 않는다.
"""

import re
from dataclasses import dataclass
from typing import NamedTuple

# 낱말 뒤에서 문맥을 읽는 범위. 쉼표, 마침표 같은 구분자가 나오면 거기서 멈춘다.
CONTEXT_WINDOW = 14
# '1차 음성, 2차 양성'은 한 검사의 이어진 결과라 끊지 않는다.
SEPARATORS = re.compile(r"[,./;\n·](?!\s*(?:\d차|재검사?)\s*(?:검사\s*)?(?:양성|음성|\())")

NEGATIVE_WORDS = re.compile(r"음성|\(\s*-\s*\)|negative")
POSITIVE_RESULT = re.compile(r"양성|\(\s*\+\s*\)|positive")
POSITIVE_WORDS = re.compile(POSITIVE_RESULT.pattern + r"|감염|확진|의심|증상|소견")
# '파보+,홍역-'처럼 검사 이름에 바로 붙은 기호. '사상충-양성', '파보+코로나 음성'의 기호는 잇는 표시다.
SIGN = re.compile(r"([-+])(?![0-9a-z가-힣])")

# 예방약, 바르는 예방 처치도 접종처럼 "병이 있다"는 뜻이 아니다.
PREVENTION_WORDS = re.compile(r"예방주사|예방약|도포")
VACCINE_WORDS = re.compile(r"접종|백신|" + PREVENTION_WORDS.pattern)
# '접종 안함', '미접종', '접종 예정'은 접종 기록이 아니다.
NOT_VACCINATED = re.compile(
    r"\s*(?:이력|기록|완료|여부|전혀|은|는|이|을|도|\s)*(?:안\s?(?:[함됨했]|되[어었])|미완료|미실시|못\s?함|없[음슴다고]|않|예정|필요|미상|불명|x(?![a-z0-9]))"
)
# 병 이름이면서 백신 이름인 낱말. 피부병 같은 다른 낱말은 옆에 '접종'이 있어도 접종 기록으로 읽지 않는다.
VACCINE_NAMES = re.compile(
    r"dhpp|fvrcp|광견|공수병|rabies|켄넬코프|코로나|ccv|홍역|디스템퍼|distemper|cdv|파보|parvo|cpv"
    r"|범백|panleuk|fpv|허피스|헤르페스|herpes|칼리시|비기관염|백혈병|felv|사상충|사사충|heartworm"
)
TEST_NAMES = re.compile(VACCINE_NAMES.pattern + r"|키트|지알디아|자이아디아|지아디아|giardia|fiv|에이즈|면역결핍")
# 낱말 뒤에 이런 말이 있으면 백신이 아니라 병 이야기다.
DISEASE_SIGNS = re.compile(r"치료|투약|완치|회복|진단|발병|걸[렸림려]|앓|있[음는고으어]|심[함하한]|후유증")
# '광견병 완료', '코로나 1차'
DOSE_DONE = re.compile(r"\s*(?:\d차\s*)?(?:완료|\d차(?=\s*(?:$|[,/)])))")

_ABOUT = r"(?:은|는|이|가|도|전혀|특이|이상|문제|의심|증상|소견|감염|이력|흔적|징후|된|적|되지|하지|보이지|발견|관찰|확인|\s)*"
# 낱말이 가리키는 상태가 없다는 말. 질문에도 쓰므로 '없나요', '없는지' 같은 물음은 뺀다.
ABSENT = re.compile(
    rf"(?:\s*(?:양성|확진)\s*(?:반응\s*)?(?:없[음슴다고]|아님)"
    rf"|{_ABOUT}(?:없(?:음|슴|다|고|이|으[나며니]|는(?![지가거데]))|아님|안\s?[함됨]"
    r"|[x×](?![a-z0-9-])|\(\s*(?:x|×|무|없음)\s*\)|(?:정상|양호|좋음)(?=\s*(?:$|[,./;\n·)]))))"
    r"|\s*\S{0,2}이상 ?없"
    rf"|{_ABOUT}(?:되지|하지|보이지)\s*않(?:음|고|은|아서|습)"
)
# '외상/질병 없음'의 '질병 없음'처럼 앞말까지 함께 없다는 말
ABSENT_WITH_ANYTHING = re.compile(
    r"\s*(?:[/·&,]|및|와|이나|또는)\s*(?:기타\s*)?(?:질병|질환|이상|특이사항|부상)\s*(?:은|는|이|도)?\s*없[음슴다고]"
)
# 검사했다는 말만 있고 결과가 없는 것
UNKNOWN_RESULT = re.compile(r"\s*(?:키트\s*)?(?:감염\s*)?(?:검사|여부)")
UNKNOWN_CONDITION = re.compile(r"\s*(?:감염\s*)?여부")
# 항체는 접종이나 지나간 감염으로도 생겨 지금 병이 있는지 말해 주지 않는다.
ANTIBODY_RESULT = re.compile(r"항체\s*(?:검사\s*)?(?:결과\s*)?(?:양성|음성|\([-+]\))")

# 나열된 낱말이 결과 하나를 함께 쓰는 경우('파보, 코로나 음성', '파보키트 음성')의 간격
RESULT_LIST_GAP = re.compile(r"(?:[\s,&+/·]{0,3}|\s?(?:및|와|과)\s?)$")
# '피부병/외상 없음'은 함께 부정하는 말이다. 쉼표는 '피부병, 외상없음'처럼 다른 말일 수 있어 뺀다.
ABSENT_LIST_GAP = re.compile(r"\s?(?:[/·&]|및)\s?$")
# 접종 나열('접종: 종합, 코로나', '종합백신 1차, 광견병 1차')의 간격
VACCINE_LIST_GAP = re.compile(r"(?:[\s,./·&+:(]|및|와|과|종합|\d차|접종|백신)*$")
VACCINE_LIST_BACK_GAP = re.compile(r"(?:[\s,/·&+]|및|와|과|\d차)*$")
COMBINED_VACCINE = re.compile(r"백신|dhpp|fvrcp|접종")
VACCINE_LIST_OPENING = re.compile(r"(접종|백신|예방주사|예방약|도포)[^,./()\n]{0,8}$")


class Reading(NamedTuple):
    """vaccination, absent, negative, positive, 모르면 None. start와 end는 그렇게 읽은 근거까지 포함한 자리다."""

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


def read_context(text: str, start: int, end: int, limit: int | None = None) -> Reading:
    """낱말이 나온 자리의 뜻을 읽는다.

    limit은 다음 낱말이 시작하는 자리다. '심장사상충 양성 파보 음성'처럼 띄어쓰기로만 나열되면
    뒤 낱말의 결과('음성')를 앞 낱말의 것으로 읽지 않도록 거기서 창을 끊는다.
    """
    term = text[start:end]
    clause = SEPARATORS.split(text[end:end + CONTEXT_WINDOW])[0]
    after = clause if limit is None else clause[:max(limit - end, 0)]
    if VACCINE_WORDS.search(term):
        return _vaccine_record(text, start, end, clause)

    # 상태가 없다는 말은 바로 이어질 때만 그 낱말의 것이다. '허피스로 기력이 없고'의 '없고'는 기력에 대한 말이다.
    absent = ABSENT.match(after)
    if absent:
        return Reading("absent", start, end + absent.end())
    if ABSENT_WITH_ANYTHING.match(text, end):
        return Reading("absent", start, end)
    antibody = ANTIBODY_RESULT.search(after)
    if antibody:
        # 자리가 어긋나지 않게 같은 길이의 빈칸으로 지운다.
        after = after[:antibody.start()] + " " * len(antibody.group()) + after[antibody.end():]
        if not (NEGATIVE_WORDS.search(after) or POSITIVE_WORDS.search(after)):
            return Reading("absent", start, end + antibody.end())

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
            return _vaccine_record(text, start, end, clause)
        return _latest_result(after, name, match, start, end)

    sign = SIGN.match(text, end) if TEST_NAMES.search(term) and not DISEASE_SIGNS.search(after) else None
    if sign:
        return Reading("positive" if sign[1] == "+" else "negative", start, sign.end())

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
    before_from = max(0, start - 4)
    before = SEPARATORS.split(text[before_from:start])[-1]
    leading = (VACCINE_WORDS if is_vaccine_name else PREVENTION_WORDS).search(before)
    if leading:
        return Reading("vaccination", start - len(before) + leading.start(), end)
    return Reading(None, start, end)


def _latest_result(after: str, name: str, match: re.Match[str], start: int, end: int) -> Reading:
    """'1차 음성 2차 양성', '음성에서 양성으로 전환'처럼 결과가 이어지면 마지막 결과를 따른다."""
    results = [
        (found.end(), context)
        for words, context in ((NEGATIVE_WORDS, "negative"), (POSITIVE_RESULT, "positive"))
        for found in words.finditer(after)
    ]
    if any(result_end == match.end() for result_end, _ in results):
        result_end, name = max(results)
        return Reading(name, start, end + result_end)
    return Reading(name, start, end + match.end())


def _vaccine_record(text: str, start: int, end: int, clause: str) -> Reading:
    """접종 낱말이 있는 자리가 접종한 기록인지, 하지 않았다는 말인지 본다."""
    # 낱말 자신이 '접종'이면 뒤의 말부터, 백신 이름이면 뒤에 오는 '접종'까지 읽는다.
    word = VACCINE_WORDS.search(clause)
    word_start = end + word.start() if word else start
    word_end = end + word.end() if word else end
    denied = NOT_VACCINATED.match(text[word_end:word_end + CONTEXT_WINDOW])
    if text[max(0, word_start - 1):word_start] == "미" or denied:
        return Reading("absent", start, word_end + (denied.end() if denied else 0))
    around = _vaccine_parentheses(text, start)
    if around:
        return Reading("vaccination", *around)
    return Reading("vaccination", start, word_end)


def _vaccine_parentheses(text: str, position: int) -> tuple[int, int] | None:
    """'접종(종합백신/코로나장염/광견병)'처럼 접종 괄호 안에 있으면 '접종'부터 닫는 괄호까지의 자리."""
    for open_index in range(position - 1, -1, -1):
        if text[open_index] == "(" and closing_parenthesis(text, open_index) > position:
            opening = VACCINE_LIST_OPENING.search(text, 0, open_index)
            if opening is None or DISEASE_SIGNS.search(opening.group()):
                return None
            close_index = closing_parenthesis(text, open_index)
            # 닫는 괄호가 없으면 낱말마다 자기 자리까지만 본다.
            last = close_index + 1 if close_index < len(text) else position + 1
            return opening.start(), last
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
        _share_result(text, current, following)
        _share_vaccine_after(text, current, following)
    for previous, current in zip(hits, hits[1:]):
        _share_vaccine_before(text, previous, current)
    if in_notice:
        for hit in hits:
            _mark_unknown_result(text, hit)


def _share_result(text: str, current: Hit, following: Hit) -> None:
    if current.context is not None:
        return
    gap = text[current.end:following.start]
    if following.context in {"negative", "positive"}:
        # '유선종양, 심장사상충 음성'처럼 검사 이름이 아닌 것은 이어받지 않는다.
        shared = TEST_NAMES.search(current.alias) and TEST_NAMES.search(following.alias) and RESULT_LIST_GAP.match(gap)
    elif following.context == "absent":
        # 쉼표로 나열했으면 풀이가 같은 말('구토, 설사 없음')만 함께 부정한 것으로 본다.
        shared = ABSENT_LIST_GAP.match(gap) or (
            current.entry_ids & following.entry_ids and RESULT_LIST_GAP.match(gap)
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
    if COMBINED_VACCINE.search(following.alias) and "," in gap:
        return
    current.reading = Reading("vaccination", current.start, following.reading.end)


def _share_vaccine_before(text: str, previous: Hit, current: Hit) -> None:
    """'접종: 종합백신, 켄넬코프'의 켄넬코프. '접종완료, 허피스'처럼 접종 이야기가 끝난 뒤의 이름은 병으로 둔다."""
    if previous.context != "vaccination" or not (
        VACCINE_NAMES.search(current.alias) or VACCINE_WORDS.search(current.alias)
    ):
        return
    if "완료" in previous.alias or not VACCINE_LIST_GAP.match(text[previous.end:current.start]):
        return
    if current.context == "vaccination":
        current.reading = current.reading._replace(start=min(previous.reading.start, current.reading.start))
    elif current.context is None and not DISEASE_SIGNS.search(SEPARATORS.split(text[current.end:current.end + CONTEXT_WINDOW])[0]):
        current.reading = Reading("vaccination", previous.reading.start, current.end)


def _mark_unknown_result(text: str, hit: Hit) -> None:
    """공고의 '범백 검사 예정', '사상충 감염여부 확인필요'는 병이 있다는 말이 아니다."""
    own = text[hit.end:hit.reading.end]
    if not (UNKNOWN_RESULT if TEST_NAMES.search(hit.alias) else UNKNOWN_CONDITION).match(text, hit.end):
        return
    if hit.context is None or (hit.context == "positive" and own.strip() == "감염"):
        hit.reading = Reading("absent", hit.start, hit.end)
