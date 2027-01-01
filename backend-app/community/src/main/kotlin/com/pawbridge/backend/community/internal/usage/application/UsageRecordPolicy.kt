package com.pawbridge.backend.community.internal.usage.application

import java.text.Normalizer
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * 브라우저가 보낸 한 줄에서 정해 둔 것만 골라낸다. 모으고 나서 가리는 대신, 정하지 않은 값은 처음부터 받지 않는다.
 *
 * 화면 글자, 입력 중인 글자가 들어올 칸이 없고, 회원 번호는 본문이 아니라 로그인 토큰에서만 읽는다. 자유롭게 적은 글자는 검색어와 검색 지역뿐이고 연락처 모양만 가린다.
 * 이름이나 주소는 모양으로 가려내지 못한다.
 */
object UsageRecordPolicy {
    private const val MAX_PAGE = 80
    private const val MAX_TEXT = 100
    private const val MAX_DETAIL_TEXT = 60
    private const val MAX_LIST = 10
    private const val MAX_SECONDS = 1_800L
    private val MAX_DELAY: Duration = Duration.ofHours(1)

    private val PAGE = Regex("/[A-Za-z0-9:_/-]{0,199}")
    private val SCREEN_NAME = Regex("[a-z-]+")
    private val NAME = Regex("[a-z0-9_]{1,40}")
    private val TARGET_ID = Regex("[A-Za-z0-9_-]{1,40}")
    private val TARGET_TYPES = setOf("animal", "shelter", "place", "post", "report", "product")

    /** 내용이 사적인 화면. 화면 종류와 누른 사실만 남긴다. */
    private val PRIVATE_PAGES =
        setOf(
            "notes", "chats", "orders", "order-complete", "checkout", "cart", "wishlist", "mypage", "login", "oauth",
            "favorite-animals", "registered-animals",
        )

    private val DETAIL_KEYS = mapOf(
        UsageAction.PAGE_VIEW to setOf("from"),
        UsageAction.PAGE_LEAVE to setOf("seconds", "moved"),
        UsageAction.CLICK to setOf("to"),
        UsageAction.SEARCH to setOf(
            "species", "breed", "gender", "neuterStatus", "status", "minAge", "maxAge", "ageGroup", "noticeEndWithinDays",
            "region", "city", "shelterId", "intakeFrom", "intakeTo", "sort", "category", "resultCount",
        ),
    )

    /** 번호 사이에 흔히 넣는 띄어쓰기, 괄호, 점, 빗금, 여러 모양의 줄표. */
    private const val GAP = """[\s()./\-\u2010-\u2015\u2212]"""

    // 위에서부터 차례로 가린다. 주민등록번호와 카드번호를 먼저 가려야 그 일부가 전화번호로 보이지 않는다.
    private val MASKS = listOf(
        Regex("""(?<!\d)\d{6}$GAP{0,3}[1-8]\d{6}(?!\d)""") to "[주민등록번호]",
        Regex("""(?<!\d)\d{4}$GAP{0,3}\d{4}$GAP{0,3}\d{4}$GAP{0,3}\d{4}(?!\d)""") to "[카드번호]",
        Regex("""\+82$GAP{0,3}0?\d{1,3}$GAP{0,3}\d{3,4}$GAP{0,3}\d{4}(?!\d)""") to "[전화번호]",
        // 휴대전화와 안심번호(050x)
        Regex("""(?<!\d)0(?:1[016789]|50\d)$GAP{0,3}\d{3,4}$GAP{0,3}\d{4}(?!\d)""") to "[전화번호]",
        // 지역번호는 구분 기호가 있을 때만 본다. 숫자만 이어진 보호소 등록번호와 헷갈리지 않게 한다.
        Regex("""(?<!\d)0\d{1,2}$GAP{1,3}\d{3,4}$GAP{1,3}\d{4}(?!\d)""") to "[전화번호]",
        Regex("""[\p{L}\p{N}._%+-]+@[\p{L}\p{N}.-]+\.\p{L}{2,}""") to "[이메일]",
    )

    /** 저장할 수 있는 줄로 바꾼다. 무슨 일이 어느 화면에서 있었는지 알 수 없으면 null이다. */
    fun accept(item: UsageItem, now: Instant): UsageRecord? {
        val action = UsageAction.entries.firstOrNull { it.name == item.action } ?: return null
        val page = page(item.page) ?: return null
        val pageId = uuid(item.pageId) ?: return null
        val area = page.split("/")[1]
        if (area == "admin") {
            return null
        }
        val open = area !in PRIVATE_PAGES
        val target = if (open) target(item) else null
        return UsageRecord(
            action = action,
            page = page,
            pageId = pageId,
            occurredAt = occurredAt(item.agoMillis, now),
            name = item.name?.takeIf(NAME::matches),
            targetType = target?.first,
            targetId = target?.second,
            searchText = if (open && action == UsageAction.SEARCH) text(item.searchText, MAX_TEXT) else null,
            detail = detail(action, item.detail.orEmpty(), open),
        )
    }

    /** 우리가 정한 화면 이름(영문 소문자)만 남긴다. 번호, 채팅방 UUID, 없는 주소에 적힌 글자는 모두 :id가 된다. */
    private fun page(value: String?): String? {
        if (value == null || !PAGE.matches(value)) {
            return null
        }
        val kind = value.split("/").filter(String::isNotEmpty)
            .joinToString("/", prefix = "/") { if (SCREEN_NAME.matches(it)) it else ":id" }
        return kind.takeIf { it.length <= MAX_PAGE }
    }

    private fun uuid(value: String?): UUID? =
        try {
            value?.takeIf { it.length == 36 }?.let(UUID::fromString)
        } catch (malformed: IllegalArgumentException) {
            null
        }

    private fun occurredAt(agoMillis: Long?, now: Instant): Instant =
        if (agoMillis != null && agoMillis in 0..MAX_DELAY.toMillis()) now.minusMillis(agoMillis) else now

    private fun target(item: UsageItem): Pair<String, String>? {
        val type = item.targetType?.takeIf { it in TARGET_TYPES } ?: return null
        val id = item.targetId?.takeIf(TARGET_ID::matches) ?: return null
        return type to id
    }

    private fun detail(action: UsageAction, sent: Map<String, Any?>, open: Boolean): Map<String, Any> {
        val kept = LinkedHashMap<String, Any>()
        for (key in DETAIL_KEYS.getValue(action)) {
            // 머문 시간과 움직임은 사적인 화면에서도 내용이 아니다.
            if (!open && action != UsageAction.PAGE_LEAVE) {
                break
            }
            value(key, sent[key])?.let { kept[key] = it }
        }
        return kept
    }

    private fun value(key: String, sent: Any?): Any? =
        when {
            key == "seconds" -> (sent as? Number)?.toLong()?.takeIf { it >= 0 }?.coerceAtMost(MAX_SECONDS)
            key == "to" || key == "from" -> page(sent as? String)
            sent is Boolean -> sent
            sent is Number -> sent.toLong()
            sent is String -> text(sent, MAX_DETAIL_TEXT)
            sent is List<*> -> sent.take(MAX_LIST).mapNotNull { text(it as? String, MAX_DETAIL_TEXT) }.takeIf { it.isNotEmpty() }
            else -> null
        }

    /** 가린 뒤에도 정한 길이를 넘으면 자르지 않고 버린다. 자르면 가려야 할 번호가 잘려 남을 수 있다. */
    private fun text(value: String?, max: Int): String? {
        if (value == null || value.length > max * 2) {
            return null
        }
        // 전각 숫자처럼 모양만 다른 글자를 먼저 맞춘다.
        return MASKS.fold(Normalizer.normalize(value, Normalizer.Form.NFKC)) { masked, (pattern, label) -> pattern.replace(masked, label) }
            .trim()
            .takeIf { it.isNotEmpty() && it.length <= max }
    }
}
