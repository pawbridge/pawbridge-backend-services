"""건강 해설 검색기.

모든 검색기는 search(notice_text, question, species)로 해설 목록을 돌려준다.
이 모양을 지켜야 규칙, 벡터, 하이브리드 검색기를 바꿔 끼우고 입양 상담 에이전트의 도구로 쓸 수 있다.
"""

import re
import unicodedata
from dataclasses import dataclass
from typing import Protocol

from app.chatbot.health.context import DISEASE_SIGNS, Hit, Reading, read_context, read_together
from app.chatbot.health.knowledge import HealthEntry

MAX_RESULTS = 3

# 공고 결과 순서: 병이 있는 것(양성, 상태) → 음성 → 접종 표기. 같은 등급은 글 순서.
CONTEXT_ORDER = {"positive": 0, "any": 0, "negative": 1, "vaccination": 2}
# 공고에 낱말은 있지만 이 동물의 상태는 아닌 문맥과, 그 낱말의 일반 정보를 찾을 때 쓸 문맥
NOT_A_STATE: dict[str, str | None] = {"unknown": None, "unvaccinated": "vaccination"}
HANGUL = re.compile(r"[가-힣]")
# '파보바이러스 집중치료중'처럼 병 이름과 치료 사이에 낱말이 끼어도 읽는 길이와, 다른 이야기로 넘어가는 자리
ILL_WINDOW = 14
NOTE_BREAK = re.compile(r"[,./\n]")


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
    # 공고에 음성으로 적힌 병의 해설(일반 정보). 이 동물이 그 병에 걸렸다는 뜻이 아니다.
    negative_in_notice: bool = False


class HealthRetriever(Protocol):
    def search(self, notice_text: str | None, question: str | None, species: str | None) -> list[HealthMatch]:
        ...

    def diseases_negative_in_notice(self, notice_text: str | None, query: str | None, species: str | None) -> list[HealthMatch]:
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
        # 낱말이 정규식 저장 한도(512개)를 넘으면 찾을 때마다 새로 만들어 느려지므로 미리 만들어 둔다.
        self._aliases_longest_first = [
            (alias, re.compile(re.escape(alias))) for alias in sorted(self._alias_map, key=len, reverse=True)
        ]
        # 독성 음식 이름은 공고에 털색("초콜릿색")이나 발견 장소("포도밭")로 나온다. 질문에서만 찾는다.
        self._question_only = {alias for alias, found in self._alias_map.items() if all(entry.match.by_name_only for entry in found)}
        # 별칭이 다른 낱말(지명 등)의 일부로 나오는 표현. 어느 해설에 적혀 있든
        # 이 표현이 차지한 자리에서는 아무 해설도 찾지 않는다.
        excludes = {normalize_text(phrase) for entry in entries for phrase in entry.match.exclude}
        self._excludes = [re.compile(re.escape(phrase)) for phrase in excludes]
        self._notice_excludes = [
            re.compile(pattern) for entry in entries for pattern in entry.match.exclude_in_notice
        ]

    def search(self, notice_text: str | None, question: str | None, species: str | None) -> list[HealthMatch]:
        wanted_species = normalize_species(species)
        notice_hits = self._find(normalize_text(notice_text), in_notice=True)
        question_hits = self._find(normalize_text(question), in_notice=False)

        stated = self._stated_entry_ids(notice_hits, wanted_species)
        named_as_ill = self._named_as_ill_entry_ids(normalize_text(notice_text))
        results: dict[str, HealthMatch] = {}
        # 사용자가 직접 물은 용어를 먼저 둔다. 문맥은 질문에 없으면 공고에서 가져온다.
        for alias, context in question_hits:
            # 질문의 '사상충'과 공고의 '심장사상충'처럼 별칭이 달라도 같은 해설을 가리키면 공고의 문맥을 따른다.
            in_notice, notice_context = self._same_topic_in_notice(alias, notice_hits)
            # 공고에 '검사 예정', '미접종'만 있으면 이 동물의 상태로 답하지 않고 그 낱말의 일반 정보로 답한다.
            used_context = context or NOT_A_STATE.get(notice_context or "", notice_context)
            # 공고에 없는 병 이름을 물었으면 문맥이 없어도 병 해설로 답한다.
            # 공고에 결과 없이 이름만 있으면('홍역키트 검사') 양성으로 짐작하지 않는다.
            for chosen in self._choose_entries(alias, used_context, wanted_species, allow_positive_fallback=not in_notice):
                reason = f"질문의 '{alias}'({used_context or '문맥 없음'})"
                # "심장사상충 음성" 공고에 "심장사상충에 감염되면 어떻게 돼요?"라고 물으면 질문의 '감염' 때문에 병 해설을 찾지만,
                # 공고가 말하는 상태가 아니므로 일반 정보다. "파보 치료중"은 결과가 없어도 공고에 적힌 병이다.
                ill = in_notice and notice_context is None and chosen.id in named_as_ill
                basis = "notice" if chosen.id in stated or ill else "question"
                negative = basis == "question" and notice_context == "negative"
                results.setdefault(chosen.id, HealthMatch(chosen, 1.0, reason, basis, negative_in_notice=negative))
        notice_matches: list[HealthMatch] = []
        for alias, context in notice_hits:
            # 공고에 결과 없이 이름만 있으면('파보 키트 검사') 양성으로 짐작하지 않는다.
            for chosen in self._choose_entries(alias, context, wanted_species, allow_positive_fallback=False):
                reason = f"공고의 '{alias}'({context or '문맥 없음'})"
                notice_matches.append(HealthMatch(chosen, 0.9, reason))
        # 최대 3개에서 밀려도 병 해설이 남도록 병이 있는 것 → 음성 → 접종 표기 순으로 둔다(stable sort라 같은 등급은 글 순서).
        asked = set(results)
        for match in sorted(notice_matches, key=lambda item: CONTEXT_ORDER[item.entry.match.context]):
            results.setdefault(match.entry.id, match)
        # 양성으로 확인된 병은 '마름', '피부 각질' 같은 상태가 앞에 여럿 적혀 있어도 3개 안에 남긴다. 순서는 바꾸지 않는다.
        kept = sorted(
            results.values(),
            key=lambda item: (
                item.entry.id not in asked, CONTEXT_ORDER[item.entry.match.context], item.entry.match.context != "positive"
            ),
        )[:MAX_RESULTS]
        return [match for match in results.values() if match in kept]

    def blocked_entry_ids(self, notice_text: str | None, question: str | None, species: str | None) -> set[str]:
        """'피부병 없음', '사상충 음성', '접종(코로나장염)'처럼 규칙이 병 해설을 막은 자리의 해설 id.

        하이브리드 검색에서 벡터가 이 해설을 다시 넣지 못하게 한다.
        """
        wanted_species = normalize_species(species)
        blocked = set()
        for text, in_notice in ((notice_text, True), (question, False)):
            for alias, found_context in self._find(normalize_text(text), in_notice):
                context = NOT_A_STATE.get(found_context or "", found_context)
                if context not in {"absent", "negative", "vaccination"}:
                    continue
                for entry in self._entries_for(alias):
                    if entry.match.by_name_only or wanted_species and wanted_species not in entry.species:
                        continue
                    if entry.match.context != context:
                        blocked.add(entry.id)
        return blocked

    def diseases_negative_in_notice(self, notice_text: str | None, query: str | None, species: str | None) -> list[HealthMatch]:
        """검색어에 있는 병 가운데 공고에 음성으로 적힌 병의 해설.

        search는 음성 공고에 병 해설을 붙이지 않는다(그 병에 걸린 것처럼 보인다). 그래서 "범백 음성" 공고에서
        "다른 고양이한테 옮나요?"라고 물으면 병 자체에 관한 근거가 없었다. 상담 에이전트가 그 병을 직접 검색했을 때만 쓴다.
        """
        wanted_species = normalize_species(species)
        notice_hits = self._find(normalize_text(notice_text), in_notice=True)
        # "파보 음성. 재검 파보 양성"처럼 양성으로도 적힌 병은 음성으로 적힌 병이라고 하지 않는다.
        stated = self._stated_entry_ids(notice_hits, wanted_species)
        found: dict[str, HealthMatch] = {}
        for alias, _ in self._find(normalize_text(query), in_notice=False):
            if self._same_topic_in_notice(alias, notice_hits)[1] != "negative":
                continue
            for entry in self._choose_entries(alias, "positive", wanted_species, allow_positive_fallback=True):
                if entry.id in stated:
                    continue
                reason = f"공고에 음성인 '{alias}'"
                found.setdefault(entry.id, HealthMatch(entry, 1.0, reason, "question", negative_in_notice=True))
        return list(found.values())[:MAX_RESULTS]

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
        for phrase in self._excludes + (self._notice_excludes if in_notice else []):
            for found in phrase.finditer(text):
                for index in range(*found.span(phrase.groups)):
                    taken[index] = True
        for alias, pattern in self._aliases_longest_first:
            if in_notice and alias in self._question_only:
                continue
            for found in pattern.finditer(text):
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
            hit.reading = read_context(text, hit.start, hit.end, limit, in_notice)
        read_together(text, hits, in_notice)
        return hits

    def _stated_entry_ids(self, notice_hits: list[tuple[str, str | None]], species: str | None) -> set[str]:
        """공고만 보고 붙는 해설 id. 이 동물의 상태로 말해도 되는 것이다."""
        return {
            entry.id for alias, context in notice_hits
            for entry in self._choose_entries(alias, context, species, allow_positive_fallback=False)
        }

    def _named_as_ill_entry_ids(self, notice: str) -> set[str]:
        """'파보 치료중', '홍역 진단'처럼 양성이라는 말 없이 앓는다고 적힌 병의 해설 id.

        결과 없이 이름만 적힌 공고는 대부분 '파보,홍역키트검사, 종합백신' 같은 검사 목록이라, 병 이름 바로 뒤의 말까지 본다.
        """
        hits = self._locate(notice, in_notice=True)
        found = set()
        for index, hit in enumerate(hits):
            limit = hits[index + 1].start if index + 1 < len(hits) else len(notice)
            after = NOTE_BREAK.split(notice[hit.end:min(limit, hit.end + ILL_WINDOW)])[0]
            if hit.context is None and DISEASE_SIGNS.search(after):
                found |= {entry.id for entry in self._entries_for(hit.alias) if entry.match.context == "positive"}
        return found

    def _same_topic_in_notice(self, alias: str, notice_hits: list[tuple[str, str | None]]) -> tuple[bool, str | None]:
        """질문의 별칭과 같은 병이나 상태를 가리키는 공고 별칭이 있는지, 있으면 그 문맥은 무엇인지."""
        topic = self._topic(alias)
        contexts = [
            context for notice_alias, context in notice_hits
            if self._shares_topic(topic & self._topic(notice_alias), context)
        ]
        # '범백 검사 완료, 범백 양성'처럼 상태가 정해진 자리가 따로 있으면 그것을 먼저 따른다.
        settled = [context for context in contexts if context and context not in NOT_A_STATE]
        unsettled = [context for context in contexts if context in NOT_A_STATE]
        return bool(contexts), next(iter(settled + unsettled), None)

    def _shares_topic(self, shared: set[str], context: str | None) -> bool:
        """함께 가리키는 해설이 접종 해설뿐이면 접종 이야기일 때만 같은 주제다.

        코로나장염과 켄넬코프는 접종 해설이 같지만 다른 병이라, "코로나장염 음성"은 켄넬코프 결과가 아니다.
        """
        if context in {"vaccination", "unvaccinated"}:
            return bool(shared)
        return any(self._entries[entry_id].match.context != "vaccination" for entry_id in shared)

    def _topic(self, alias: str) -> set[str]:
        """별칭이 어느 병이나 상태를 가리키는지 나타내는 해설 id.

        음성 해설 하나가 파보, 홍역, 코로나 같은 여러 병을 함께 다루므로, 음성 해설이 같다고 같은 병은 아니다
        ("파보 음성" 공고는 홍역 결과를 말하지 않는다). 음성 해설밖에 없는 별칭('키트')만 그 해설을 쓴다.
        """
        entries = self._entries_for(alias)
        return {entry.id for entry in entries if entry.match.context != "negative"} or {entry.id for entry in entries}

    def _choose_entries(
        self,
        alias: str,
        context: str | None,
        species: str | None,
        allow_positive_fallback: bool,
    ) -> list[HealthEntry]:
        """별칭과 문맥에 맞는 해설을 고른다. 같은 별칭에 같은 문맥의 해설이 여럿이면 모두 돌려준다."""
        candidates = [entry for entry in self._entries_for(alias) if species is None or species in entry.species]
        # "초콜릿 먹었는데 증상 없음"은 먹지 않았다는 말이 아니다. 음식 해설은 문맥을 보지 않고 붙인다.
        named = [entry for entry in candidates if entry.match.by_name_only]
        if named:
            return named
        if context == "absent" or context in NOT_A_STATE:
            return []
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
