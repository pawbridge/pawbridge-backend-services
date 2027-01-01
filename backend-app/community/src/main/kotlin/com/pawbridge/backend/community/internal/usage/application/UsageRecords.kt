package com.pawbridge.backend.community.internal.usage.application

import java.time.Instant
import java.util.UUID

/** 화면에서 일어난 일의 종류. 무엇을 눌렀는지는 name과 target이, 검색 조건과 머문 시간은 detail이 말한다. */
enum class UsageAction { PAGE_VIEW, PAGE_LEAVE, CLICK, SEARCH }

/** 누가 보냈는가. 이름을 밝힌 로봇과 자동 조종 브라우저도 버리지 않고 표시해, 규칙이 틀렸을 때 확인할 수 있게 한다. */
enum class UsageTraffic { NORMAL, BOT, AUTOMATION }

/** 기기 종류만 남기고 User-Agent 원문은 남기지 않는다. 태블릿은 휴대기기로 보지만, 컴퓨터라고 알리는 iPad Safari는 가려내지 못한다. */
enum class UsageDevice {
    MOBILE,
    DESKTOP,
    ;

    companion object {
        private val MOBILE_AGENT = Regex("Mobi|Android|iPhone|iPad|iPod", RegexOption.IGNORE_CASE)

        /** User-Agent가 없으면 알 수 없으므로 null이다. */
        fun fromUserAgent(userAgent: String?): UsageDevice? =
            when {
                userAgent.isNullOrBlank() -> null
                MOBILE_AGENT.containsMatchIn(userAgent) -> MOBILE
                else -> DESKTOP
            }
    }
}

/** [memberId]는 로그인한 경우에만 있다. */
data class UsageClient(val traffic: UsageTraffic, val device: UsageDevice?, val memberId: Long? = null)

/** 브라우저가 보낸 그대로의 한 줄. 믿지 않는 값이라 [UsageRecordPolicy]를 거친 것만 저장한다. */
data class UsageItem(
    val action: String? = null,
    val page: String? = null,
    val pageId: String? = null,
    val agoMillis: Long? = null,
    val name: String? = null,
    val targetType: String? = null,
    val targetId: String? = null,
    val searchText: String? = null,
    val detail: Map<String, Any?>? = null,
)

data class UsageRecord(
    val action: UsageAction,
    val page: String,
    val pageId: UUID,
    val occurredAt: Instant,
    val name: String?,
    val targetType: String?,
    val targetId: String?,
    val searchText: String?,
    val detail: Map<String, Any>,
)
