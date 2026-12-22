"""건강 해설 검색기.

모든 검색기는 search(notice_text, question, species)로 해설 목록을 돌려준다.
이 모양을 지켜야 규칙, 벡터, 하이브리드 검색기를 바꿔 끼우고 입양 상담 에이전트의 도구로 쓸 수 있다.
"""

import re
import unicodedata
from dataclasses import dataclass
from typing import Protocol

from app.chatbot.health.context import Hit, Reading, read_context, read_together
from app.chatbot.health.knowledge import HealthEntry

MAX_RESULTS = 3

# 공고 결과 순서: 병이 있는 것(양성, 상태) → 음성 → 접종 표기. 같은 등급은 글 순서.
CONTEXT_ORDER = {"positive": 0, "any": 0, "negative": 1, "vaccination": 2}
HANGUL = re.compile(r"[가-힣]")


@dataclass(frozen=True)
class NoticeAliasMatch:
    """공고 글에서 별칭을 찾은 한 자리와 그 자리에 붙는 해설. 자리는 normalize_text를 거친 글 기준이다."""

    start: int
    end: int
    alias: str
    context: str | None
    # 문맥을 정한 말('양성', '(-)', '접종')까지 포함한 자리
    phrase_start: int
    phrase_end: int
    # 이 동물의 종에 붙는 해설 id
    entry_ids: tuple[str, ...]
    # 종을 가리지 않으면 붙는 해설 id. entry_ids가 비었는데 여기에 있으면 그 종의 해설만 없는 자리다.
    any_species_entry_ids: tuple[str, ...]


@dataclass(frozen=True)
class HealthMatch:
    entry: HealthEntry
    score: float
    reason: str
    # notice: 공고에 적힌 상태로 찾음(이 동물의 상태). question: 질문에만 나온 용어로 찾음(일반 정보).
    basis: str = "notice"


class HealthRetriever(Protocol):
    def search(self, notice_text: str | None, question: str | None, species: str | None) -> list[HealthMatch]:
        ...


# 모양만 다른 빼기, 더하기 기호. NFKC는 바꾸지 않는다.
SIGNS = str.maketrans({"−": "-", "–": "-", "—": "-", "‒": "-", "⊖": "-", "⊕": "+"})


def normalize_text(text: str | None) -> str:
    """전각 문자를 바꾸고 소문자로 맞춘다. 띄어쓰기는 문맥 판단에 쓰므로 남긴다."""
    if not text:
        return ""
    return unicodedata.normalize("NFKC", text).lower().translate(SIGNS)


OTHER_SPECIES = "other"


def normalize_species(species: str | None) -> str | None:
    """dog, cat, 그 밖의 동물(other), 모르면 None."""
    if not species:
        return None
    value = species.strip().lower()
    if value in {"dog", "개", "강아지"}:
        return "dog"
    if value in {"cat", "고양이"}:
        return "cat"
    if value in {"etc", "기타"}:
        # 거북이, 토끼 같은 동물에는 개, 고양이 해설을 붙이지 않는다.
        return OTHER_SPECIES
    return None


def _stands_alone(text: str, start: int, end: int) -> bool:
    """한 글자 별칭('옴')이 '나옴'처럼 다른 낱말의 일부가 아닌지 본다."""
    before = text[start - 1] if start > 0 else ""
    after = text[end] if end < len(text) else ""
    return not HANGUL.match(before) and not HANGUL.match(after)


class RuleHealthRetriever:
    """별칭 사전과 문맥 규칙으로 해설을 찾는다."""

    def __init__(self, entries: list[HealthEntry]):
        self._entries = {entry.id: entry for entry in entries}
        self._alias_map: dict[str, list[HealthEntry]] = {}
        for entry in entries:
            for alias in entry.match.aliases:
                self._alias_map.setdefault(normalize_text(alias), []).append(entry)
        # 긴 별칭을 먼저 찾아 '심장사상충' 안의 '사상충'을 두 번 세지 않는다.
        self._aliases_longest_first = sorted(self._alias_map, key=len, reverse=True)
        # 별칭이 다른 낱말(지명 등)의 일부로 나오는 표현. 어느 해설에 적혀 있든
        # 이 표현이 차지한 자리에서는 아무 해설도 찾지 않는다.
        self._excludes = sorted(
            {normalize_text(phrase) for entry in entries for phrase in entry.match.exclude},
            key=len,
            reverse=True,
        )

    def search(self, notice_text: str | None, question: str | None, species: str | None) -> list[HealthMatch]:
        ...


# 모양만 다른 빼기, 더하기 기호. NFKC는 바꾸지 않는다.
SIGNS = str.maketrans({"−": "-", "–": "-", "—": "-", "‒": "-", "⊖": "-", "⊕": "+"})


def normalize_text(text: str | None) -> str:
    """전각 문자를 바꾸고 소문자로 맞춘다. 띄어쓰기는 문맥 판단에 쓰므로 남긴다."""
    if not text:
        return ""
    return unicodedata.normalize("NFKC", text).lower().translate(SIGNS)


OTHER_SPECIES = "other"


def normalize_species(species: str | None) -> str | None:
    """dog, cat, 그 밖의 동물(other), 모르면 None."""
    if not species:
        return None
    value = species.strip().lower()
    if value in {"dog", "개", "강아지"}:
        return "dog"
    if value in {"cat", "고양이"}:
        return "cat"
    if value in {"etc", "기타"}:
        # 거북이, 토끼 같은 동물에는 개, 고양이 해설을 붙이지 않는다.
        return OTHER_SPECIES
    return None


def _stands_alone(text: str, start: int, end: int) -> bool:
    """한 글자 별칭('옴')이 '나옴'처럼 다른 낱말의 일부가 아닌지 본다."""
    before = text[start - 1] if start > 0 else ""
    after = text[end] if end < len(text) else ""
    return not HANGUL.match(before) and not HANGUL.match(after)


class RuleHealthRetriever:
    """별칭 사전과 문맥 규칙으로 해설을 찾는다."""

    def __init__(self, entries: list[HealthEntry]):
        self._entries = {entry.id: entry for entry in entries}
        self._alias_map: dict[str, list[HealthEntry]] = {}
        for entry in entries:
            for alias in entry.match.aliases:
                self._alias_map.setdefault(normalize_text(alias), []).append(entry)
        # 긴 별칭을 먼저 찾아 '심장사상충' 안의 '사상충'을 두 번 세지 않는다.
        self._aliases_longest_first = sorted(self._alias_map, key=len, reverse=True)
        # 별칭이 다른 낱말(지명 등)의 일부로 나오는 표현. 어느 해설에 적혀 있든
        # 이 표현이 차지한 자리에서는 아무 해설도 찾지 않는다.
        self._excludes = sorted(
            {normalize_text(phrase) for entry in entries for phrase in entry.match.exclude},
            key=len,
            reverse=True,
        )
        # 양성과 음성 해설이 나뉘는 검사 용어(사상충, 파보 등)
        self._test_aliases = {
            alias
            for alias, alias_entries in self._alias_map.items()
            if {entry.match.context for entry in alias_entries} & {"positive", "negative"}
        }

    def search(self, notice_text: str | None, question: str | None, species: str | None) -> list[HealthMatch]:
        wanted_species = normalize_species(species)
        notice_hits = self._find(normalize_text(notice_text), in_notice=True)
        question_hits = self._find(normalize_text(question), in_notice=False)

        results: dict[str, HealthMatch] = {}
        # 사용자가 직접 물은 용어를 먼저 둔다. 문맥은 질문에 없으면 공고에서 가져온다.
        for alias, context in question_hits:
            # 질문의 '사상충'과 공고의 '심장사상충'처럼 별칭이 달라도 같은 해설을 가리키면 공고의 문맥을 따른다.
            in_notice, notice_context = self._same_topic_in_notice(alias, notice_hits)
            used_context = context or notice_context
            # 공고에 없는 병 이름을 물었으면 문맥이 없어도 병 해설로 답한다.
            # 공고에 결과 없이 이름만 있으면('홍역키트 검사') 양성으로 짐작하지 않는다.
            for chosen in self._choose_entries(alias, used_context, wanted_species, allow_positive_fallback=not in_notice):
                reason = f"질문의 '{alias}'({used_context or '문맥 없음'})"
                # 공고에도 같은 주제가 있으면 이 동물의 상태이고, 질문에만 있으면 일반 정보다.
                basis = "notice" if in_notice else "question"
                results.setdefault(chosen.id, HealthMatch(chosen, 1.0, reason, basis))
        notice_matches: list[HealthMatch] = []
        for alias, context in notice_hits:
            # 공고에 결과 없이 이름만 있으면('파보 키트 검사') 양성으로 짐작하지 않는다.
            for chosen in self._choose_entries(alias, context, wanted_species, allow_positive_fallback=False):
                reason = f"공고의 '{alias}'({context or '문맥 없음'})"
                notice_matches.append(HealthMatch(chosen, 0.9, reason))
        # 최대 3개에서 밀려도 병 해설이 남도록 병이 있는 것 → 음성 → 접종 표기 순으로 둔다(stable sort라 같은 등급은 글 순서).
        for match in sorted(notice_matches, key=lambda item: CONTEXT_ORDER[item.entry.match.context]):
            results.setdefault(match.entry.id, match)
        return list(results.values())[:MAX_RESULTS]

    def blocked_entry_ids(self, notice_text: str | None, question: str | None, species: str | None) -> set[str]:
        """'피부병 없음', '사상충 음성', '접종(코로나장염)'처럼 규칙이 병 해설을 막은 자리의 해설 id.

        하이브리드 검색에서 벡터가 이 해설을 다시 넣지 못하게 한다.
        """
        wanted_species = normalize_species(species)
        blocked = set()
        for text, in_notice in ((notice_text, True), (question, False)):
            for alias, context in self._find(normalize_text(text), in_notice):
                if context not in {"absent", "negative", "vaccination"}:
                    continue
                for entry in self._entries_for(alias):
                    if wanted_species and wanted_species not in entry.species:
                        continue
                    if entry.match.context != context:
                        blocked.add(entry.id)
        return blocked

    def notice_alias_matches(self, notice_text: str | None, species: str | None) -> list[NoticeAliasMatch]:
        """공고 글에서 별칭을 찾은 자리마다, search가 공고를 근거로 붙이는 해설을 돌려준다.

        search는 해설을 최대 3개만 돌려주고 어느 자리에서 찾았는지 알려 주지 않는다.
        해설 빈틈 찾기 도구가 해설이 붙지 않는 자리를 보려고 쓴다. 조회만 하고 검색 결과에는 영향을 주지 않는다.
        """
        wanted_species = normalize_species(species)
        matches = []
        for hit in self._locate(normalize_text(notice_text), in_notice=True):
            chosen = self._choose_entries(hit.alias, hit.context, wanted_species, allow_positive_fallback=False)
            chosen_any_species = self._choose_entries(hit.alias, hit.context, None, allow_positive_fallback=False)
            matches.append(
                NoticeAliasMatch(
                    start=hit.start,
                    end=hit.end,
                    alias=hit.alias,
                    context=hit.context,
                    phrase_start=hit.reading.start,
                    phrase_end=hit.reading.end,
                    entry_ids=tuple(entry.id for entry in chosen),
                    any_species_entry_ids=tuple(entry.id for entry in chosen_any_species),
                )
            )
        return matches

    def entry(self, entry_id: str) -> HealthEntry:
        return self._entries[entry_id]

    def _find(self, text: str, in_notice: bool) -> list[tuple[str, str | None]]:
        """글 속의 별칭과 그 자리의 문맥을 앞에서부터 순서대로 돌려준다."""
        return [(hit.alias, hit.context) for hit in self._locate(text, in_notice)]

    def _locate(self, text: str, in_notice: bool) -> list[Hit]:
        """글 속의 별칭 자리와 문맥을 앞에서부터 순서대로 돌려준다. 이미 찾은 자리는 다시 쓰지 않는다."""
        hits: list[Hit] = []
        taken = [False] * len(text)
        for phrase in self._excludes:
            for found in re.finditer(re.escape(phrase), text):
                for index in range(*found.span()):
                    taken[index] = True
        for alias in self._aliases_longest_first:
            for found in re.finditer(re.escape(alias), text):
                start, end = found.span()
                if any(taken[start:end]):
                    continue
                if len(alias) == 1 and not _stands_alone(text, start, end):
                    continue
                for index in range(start, end):
                    taken[index] = True
                entry_ids = frozenset(entry.id for entry in self._entries_for(alias))
                hits.append(Hit(start, end, alias, Reading(None, start, end), entry_ids))
        hits.sort(key=lambda hit: hit.start)
        # 문맥은 다음 용어가 시작하는 자리까지만 읽는다(별칭을 다 찾은 뒤에 정해야 다음 자리를 안다).
        for index, hit in enumerate(hits):
            limit = hits[index + 1].start if index + 1 < len(hits) else None
            hit.reading = read_context(text, hit.start, hit.end, limit)
        read_together(text, hits, in_notice)
        return hits

    def _same_topic_in_notice(self, alias: str, notice_hits: list[tuple[str, str | None]]) -> tuple[bool, str | None]:
        """질문의 별칭과 같은 해설을 가리키는 공고 별칭이 있는지, 있으면 그 문맥은 무엇인지."""
        topic = {entry.id for entry in self._entries_for(alias)}
        in_notice = False
        for notice_alias, context in notice_hits:
            if topic & {entry.id for entry in self._entries_for(notice_alias)}:
                in_notice = True
                if context:
                    return True, context
        return in_notice, None

    def _choose_entries(
        self,
        alias: str,
        context: str | None,
        species: str | None,
        allow_positive_fallback: bool,
    ) -> list[HealthEntry]:
        """별칭과 문맥에 맞는 해설을 고른다. 같은 별칭에 같은 문맥의 해설이 여럿이면 모두 돌려준다."""
        if context == "absent":
            return []
        candidates = [entry for entry in self._entries_for(alias) if species is None or species in entry.species]
        by_context: dict[str, list[HealthEntry]] = {}
        for entry in candidates:
            by_context.setdefault(entry.match.context, []).append(entry)
        if context in by_context:
            return by_context[context]
        # 문맥이 접종이나 음성인데 맞는 해설이 없으면 병 해설을 붙이지 않는다.
        if context in {"negative", "vaccination"}:
            return []
        if "any" in by_context:
            return by_context["any"]
        if context == "positive" or allow_positive_fallback:
            return by_context.get("positive", [])
        return []

    def _entries_for(self, alias: str) -> list[HealthEntry]:
        return self._alias_map.get(alias, [])
