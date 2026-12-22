"""공고 글에 적힌 건강 표현과 그 풀이를 뽑는다(동물 상세 화면의 '특징' 칸).

낱말을 찾고 풀이를 고르는 규칙은 챗봇과 같은 RuleHealthRetriever를 쓴다. 여기서는 어디부터 어디까지를
한 표현으로 보여 줄지만 정한다. 글자는 공고에 적힌 그대로 쓰고 새 이름을 붙이지 않는다.
"""

import re
import unicodedata
from dataclasses import dataclass, field

from app.chatbot.health.answer import build_evidence, health_cards, sources_for
from app.chatbot.health.retriever import (
    ABSENT_WORDS,
    CONTEXT_ORDER,
    CONTEXT_WINDOW,
    NEGATIVE_WORDS,
    POSITIVE_WORDS,
    SEPARATORS,
    VACCINE_WORDS,
    HealthMatch,
    NoticeAliasMatch,
    RuleHealthRetriever,
    inside_vaccine_list,
    normalize_text,
)

RESULT_WORDS = {"negative": NEGATIVE_WORDS, "positive": POSITIVE_WORDS, "vaccination": VACCINE_WORDS}
# 낱말 앞에 붙은 글자('뒷다리 절단'의 '뒷')를 함께 보여 줄 최대 길이. 더 길면 띄어쓰기 없이 이어 쓴 다른 말로 본다.
MAX_WORD_PREFIX = 4
WORD_PREFIX = re.compile(r"[0-9a-z가-힣]*$")
OTHER_RESULT = re.compile("|".join(words.pattern for words in (*RESULT_WORDS.values(), ABSENT_WORDS)))
# '기력이 없', '예후가 좋지'처럼 말 중간에서 끝나는 사전 낱말과, 그 뒤에 이어 보여 줄 나머지 말
UNFINISHED = re.compile(r" .*[없못절옇러좋지라봐]$")
REST_OF_WORD = re.compile(r"[가-힣]{0,4}")
REST_OF_PHRASE = re.compile(r"[가-힣]{0,4}(?: ?(?:않|못|함)[가-힣]{0,3})?")
# 풀이가 같은 이웃 표현을 한 표현으로 묶는 간격('파보(-) 코로나(-)')
NEIGHBOUR_GAP = re.compile(r"^[\s,&+/·]{1,3}$")


@dataclass
class _Expression:
    """normalize_text를 거친 글에서 한 표현이 차지하는 자리와 거기 붙는 풀이 id(글 순서)."""

    start: int
    end: int
    entry_ids: list[str] = field(default_factory=list)


def health_notes(retriever: RuleHealthRetriever, notice_text: str | None, species: str | None) -> list[dict]:
    """공고에 적힌 표현마다 글자(text)와 풀이(notes)를 돌려준다.

    순서는 병이나 증상, 음성, 접종이고 같은 등급은 글 순서다. 챗봇 검색과 달리 개수를 자르지 않는다.
    앞 표현에서 이미 보여 준 풀이만 남은 표현은 뺀다.
    """
    text = normalize_text(notice_text)
    expressions = _join_same_notes(text, _expressions(text, retriever.notice_alias_matches(notice_text, species)))

    shown: set[str] = set()
    kept = []
    for expression in expressions:
        if set(expression.entry_ids) <= shown:
            continue
        shown.update(expression.entry_ids)
        kept.append(expression)
    kept.sort(key=lambda item: min(CONTEXT_ORDER[retriever.entry(name).match.context] for name in item.entry_ids))

    written = _WrittenText(notice_text or "")
    return [
        {
            "text": written.slice(expression.start, expression.end),
            "notes": [_note(retriever, entry_id, species) for entry_id in expression.entry_ids],
        }
        for expression in kept
    ]


def _note(retriever: RuleHealthRetriever, entry_id: str, species: str | None) -> dict:
    matches = [HealthMatch(retriever.entry(entry_id), 1.0, "공고 표현 풀이")]
    evidence = build_evidence(matches, species)
    [card] = health_cards(matches, species)
    return {**card, "sources": sources_for([item.number for item in evidence], evidence)}


def _expressions(text: str, hits: list[NoticeAliasMatch]) -> list[_Expression]:
    """낱말마다 보여 줄 자리를 정하고, 자리가 겹치는 것은 한 표현으로 합친다."""
    spans: list[tuple[int, int]] = [(0, 0)] * len(hits)
    # 뒤에서부터 정한다. '사상충, 파보 음성'의 사상충은 파보의 자리(음성까지)를 이어받는다.
    for index in range(len(hits) - 1, -1, -1):
        following = spans[index + 1] if index + 1 < len(hits) else None
        floor = hits[index - 1].end if index > 0 else 0
        limit = hits[index + 1].start if index + 1 < len(hits) else len(text)
        spans[index] = _span(text, hits[index], floor, limit, following)

    found = [_Expression(*span, list(hit.entry_ids)) for span, hit in zip(spans, hits) if hit.entry_ids]
    found += _parentheses(text, hits, [item.end for item in found])

    merged: list[_Expression] = []
    for item in sorted(found, key=lambda item: (item.start, item.end)):
        if merged and item.start < merged[-1].end:
            _absorb(merged[-1], item)
        else:
            merged.append(item)
    return merged


def _span(
    text: str, hit: NoticeAliasMatch, floor: int, limit: int, following: tuple[int, int] | None
) -> tuple[int, int]:
    """낱말이 시작하는 곳부터, 그 낱말의 문맥을 정한 말(양성, (-), 접종)이 끝나는 곳까지."""
    start = _word_start(text, hit.start, floor)
    end = _phrase_end(text, hit, limit)
    words = RESULT_WORDS.get(hit.context or "")
    if words is None or inside_vaccine_list(text, hit.start):
        return start, end

    window_end = hit.end + CONTEXT_WINDOW
    if hit.context != "vaccination":
        window_end = min(window_end, limit)
    window = SEPARATORS.split(text[hit.end:window_end])[0]
    result = words.search(window)
    if result:
        return start, hit.end + result.end()
    if hit.context != "vaccination":
        # 자기 결과가 없으면 나열된 다음 낱말의 결과를 함께 쓴 것이다.
        return start, following[1] if following else hit.end
    before = VACCINE_WORDS.search(text, max(0, hit.start - 4), hit.start)
    return (_word_start(text, before.start(), 0) if before else start), hit.end


def _phrase_end(text: str, hit: NoticeAliasMatch, limit: int) -> int:
    if not UNFINISHED.search(hit.alias):
        return hit.end
    rest = REST_OF_PHRASE if hit.alias.endswith(("지", "봐")) else REST_OF_WORD
    found = rest.match(text, hit.end, limit)
    return found.end() if found else hit.end


def _parentheses(text: str, hits: list[NoticeAliasMatch], expression_ends: list[int]) -> list[_Expression]:
    """괄호 안을 앞말과 한 표현으로 묶을 자리.

    '접종(종합백신/광견병)'에서 '광견병'만 떼면 병에 걸린 것처럼 읽히고, '허피스 증상(눈곱,콧물)'의 괄호는
    앞 표현을 풀어 쓴 것이다. '순함(피부병 있음)'처럼 앞말이 건강 표현이 아니면 묶지 않는다.
    """
    groups = []
    for opening in re.finditer(r"\(", text):
        open_index = opening.start()
        close_index = text.find(")", open_index)
        inside = [
            hit for hit in hits
            if hit.entry_ids and hit.start > open_index and (close_index < 0 or hit.start < close_index)
        ]
        # 닫는 괄호가 없으면 괄호 안에서 찾은 마지막 낱말까지만 본다.
        in_vaccine_list = [hit for hit in inside if inside_vaccine_list(text, hit.start)]
        if in_vaccine_list:
            vaccine = VACCINE_WORDS.search(text, max(0, open_index - 6), open_index)
            start = _word_start(text, vaccine.start(), 0) if vaccine else open_index
        elif inside and open_index in expression_ends:
            start = open_index - 1
        else:
            continue
        end = close_index + 1 if close_index >= 0 else inside[-1].end
        groups.append(_Expression(start, end))
    return groups


def _word_start(text: str, start: int, floor: int) -> int:
    # 띄어쓰기 없이 이어 쓴 '사상충음성파보양성'에서 앞 낱말의 '음성'은 파보에 붙이지 않는다.
    prefix = WORD_PREFIX.search(OTHER_RESULT.split(text[floor:start])[-1])
    length = len(prefix.group()) if prefix else 0
    return start - length if length <= MAX_WORD_PREFIX else start


def _join_same_notes(text: str, expressions: list[_Expression]) -> list[_Expression]:
    joined: list[_Expression] = []
    for item in expressions:
        previous = joined[-1] if joined else None
        if (
            previous
            and set(previous.entry_ids) == set(item.entry_ids)
            and NEIGHBOUR_GAP.match(text[previous.end:item.start])
        ):
            _absorb(previous, item)
        else:
            joined.append(item)
    return joined


def _absorb(target: _Expression, other: _Expression) -> None:
    target.end = max(target.end, other.end)
    target.entry_ids += [name for name in other.entry_ids if name not in target.entry_ids]


class _WrittenText:
    """normalize_text를 거친 글의 자리를 공고에 적힌 원래 글자로 되돌린다."""

    def __init__(self, notice_text: str):
        # 자모가 나뉜 한글(NFD)을 먼저 합친다. 보이는 글자는 같다.
        self._text = unicodedata.normalize("NFC", notice_text)
        pieces = [normalize_text(letter) for letter in self._text]
        self._positions = [index for index, piece in enumerate(pieces) for _ in piece]
        normalized = normalize_text(notice_text)
        if "".join(pieces) != normalized:
            # 글자끼리 합쳐져 자리를 맞출 수 없으면 정리된 글을 그대로 쓴다.
            self._text = normalized
            self._positions = list(range(len(normalized)))

    def slice(self, start: int, end: int) -> str:
        written = self._text[self._positions[start]:self._positions[end - 1] + 1]
        return " ".join(written.split())
