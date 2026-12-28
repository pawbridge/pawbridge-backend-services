"""공고 글에 적힌 건강 표현과 그 풀이를 뽑는다(동물 상세 화면의 '특징' 칸).

낱말을 찾고 풀이를 고르는 규칙은 챗봇과 같은 RuleHealthRetriever를 쓴다. 여기서는 어디부터 어디까지를
한 표현으로 보여 줄지만 정한다. 글자는 공고에 적힌 그대로 쓰고 새 이름을 붙이지 않는다.
"""

import re
import unicodedata
from dataclasses import dataclass, field, replace

from app.chatbot.health.answer import build_evidence, health_cards, sources_for
from app.chatbot.health.context import NEGATIVE_WORDS, POSITIVE_RESULT, POSITIVE_WORDS, VACCINE_WORDS, closing_parenthesis
from app.chatbot.health.retriever import (
    CONTEXT_ORDER,
    HealthMatch,
    NoticeAliasMatch,
    RuleHealthRetriever,
    normalize_text,
)

# 낱말 앞에 붙은 글자('뒷다리 절단'의 '뒷')를 함께 보여 줄 최대 길이. 더 길면 띄어쓰기 없이 이어 쓴 다른 말로 본다.
MAX_WORD_PREFIX = 4
WORD_PREFIX = re.compile(r"[0-9a-z가-힣]*\Z")
OTHER_RESULT = re.compile("|".join(words.pattern for words in (NEGATIVE_WORDS, POSITIVE_WORDS, VACCINE_WORDS)) + "|없[음슴다고]")
CONFIRMED = re.compile(POSITIVE_RESULT.pattern + "|확진")
# 임신, 출산, 새끼는 병이나 증상이 아니라 돌봄 이야기라 버튼으로 만들지 않는다. 챗봇은 이 해설을 계속 쓴다.
NOT_HEALTH_EXPRESSIONS = {"neonatal-young", "pregnant-nursing-mother"}
# '기력이 없', '예후가 좋지', '말랐'처럼 말 중간에서 끝나는 사전 낱말과, 그 뒤에 이어 보여 줄 나머지 말
UNFINISHED = re.compile(r" .*[없못절옇러좋지라봐않]$|(?:말랐|야위|여위|다쳤|절룩|힘이없|기운이없|안좋|좋지|안 좋)$")
REST_OF_WORD = re.compile(r"[가-힣]{0,4}")
REST_OF_PHRASE = re.compile(r"[가-힣]{0,4}(?: ?(?:않|못|함)[가-힣]{0,3})?")
# 풀이가 같은 이웃 표현을 한 표현으로 묶는 간격('파보(-) 코로나(-)')
NEIGHBOUR_GAP = re.compile(r"^[\s,&+/·]{0,3}$")


@dataclass
class _Expression:
    """normalize_text를 거친 글에서 한 표현이 차지하는 자리와 거기 붙는 풀이 id(글 순서)."""

    start: int
    end: int
    entry_ids: list[str] = field(default_factory=list)


def health_notes(retriever: RuleHealthRetriever, notice_text: str | None, species: str | None) -> list[dict]:
    """공고에 적힌 표현마다 글자(text)와 풀이(notes)를 돌려준다.

    순서는 병이나 증상, 음성, 접종이고 같은 등급은 글 순서다. 챗봇 검색과 달리 개수를 자르지 않는다.
    같은 풀이는 한 번만 보여 준다. 여러 표현에 걸리면 확진된 표현에, 없으면 먼저 나온 표현에 붙인다.
    """
    text = normalize_text(notice_text)
    hits = [
        replace(hit, entry_ids=tuple(name for name in hit.entry_ids if name not in NOT_HEALTH_EXPRESSIONS))
        for hit in retriever.notice_alias_matches(notice_text, species)
    ]
    expressions = _join_same_notes(text, _expressions(text, hits))

    shown: set[str] = set()
    for expression in sorted(expressions, key=lambda item: not CONFIRMED.search(text, item.start, item.end)):
        expression.entry_ids = [name for name in expression.entry_ids if name not in shown]
        shown.update(expression.entry_ids)
    kept = [expression for expression in expressions if expression.entry_ids]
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
    found = []
    for index, hit in enumerate(hits):
        if not hit.entry_ids:
            continue
        floor = hits[index - 1].end if index > 0 else 0
        limit = hits[index + 1].start if index + 1 < len(hits) else len(text)
        start = _word_start(text, hit.phrase_start, floor if hit.phrase_start == hit.start else 0)
        end = max(hit.phrase_end, _alias_end(text, hit, limit))
        found.append(_Expression(*_whole_parentheses(text, start, end), list(hit.entry_ids)))
    found += _explaining_parentheses(text, hits, [item.end for item in found])

    merged: list[_Expression] = []
    for item in sorted(found, key=lambda item: (item.start, item.end)):
        if merged and item.start < merged[-1].end:
            _absorb(merged[-1], item)
        else:
            merged.append(item)
    return merged


def _alias_end(text: str, hit: NoticeAliasMatch, limit: int) -> int:
    if not UNFINISHED.search(hit.alias):
        return hit.end
    rest = REST_OF_PHRASE if hit.alias.endswith(("지", "봐")) else REST_OF_WORD
    found = rest.match(text, hit.end, limit)
    return found.end() if found else hit.end


def _whole_parentheses(text: str, start: int, end: int) -> tuple[int, int]:
    """'사상충(음성', '파보,홍역) 음성'처럼 괄호 한쪽만 들어간 자리를 짝까지 넓힌다."""
    unmatched_open, unmatched_close = [], False
    for index in range(start, end):
        if text[index] == "(":
            unmatched_open.append(index)
        elif text[index] == ")":
            if unmatched_open:
                unmatched_open.pop()
            else:
                unmatched_close = True
    if unmatched_open:
        close_index = closing_parenthesis(text, unmatched_open[0])
        end = close_index + 1 if close_index < len(text) else end
    if unmatched_close:
        open_index = text.rfind("(", 0, start)
        start = _word_start(text, open_index, 0) if open_index >= 0 else start
    if "[" in text[start:end] and text[end:end + 1] == "]":
        end += 1
    return start, end


def _explaining_parentheses(text: str, hits: list[NoticeAliasMatch], expression_ends: list[int]) -> list[_Expression]:
    """앞 표현을 풀어 쓴 괄호('허피스 증상(눈곱,콧물)')를 앞 표현과 한 표현으로 묶을 자리.

    '순함(피부병 있음)'처럼 앞말이 건강 표현이 아니면 묶지 않는다.
    """
    groups = []
    for open_index in set(expression_ends):
        if text[open_index:open_index + 1] != "(":
            continue
        close_index = closing_parenthesis(text, open_index)
        inside = [hit for hit in hits if hit.entry_ids and open_index < hit.start < close_index]
        if inside:
            groups.append(_Expression(open_index - 1, close_index + 1 if close_index < len(text) else inside[-1].end))
    return groups


def _word_start(text: str, start: int, floor: int) -> int:
    # 띄어쓰기 없이 이어 쓴 '사상충음성파보양성'에서 앞 낱말의 '음성'은 파보에 붙이지 않는다.
    prefix = WORD_PREFIX.search(OTHER_RESULT.split(text[floor:start])[-1])
    # '10.28광견병'의 숫자는 날짜의 일부다.
    length = len(prefix.group()) if prefix and not prefix.group().isdigit() else 0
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
