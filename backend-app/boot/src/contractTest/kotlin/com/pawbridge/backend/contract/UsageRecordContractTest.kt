package com.pawbridge.backend.contract

import com.fasterxml.jackson.databind.ObjectMapper
import com.pawbridge.backend.community.internal.usage.application.UsageClient
import com.pawbridge.backend.community.internal.usage.application.UsageDevice
import com.pawbridge.backend.community.internal.usage.application.UsageItem
import com.pawbridge.backend.community.internal.usage.application.UsageTraffic
import com.pawbridge.backend.community.internal.usage.infrastructure.JdbcUsageRecordStore
import com.pawbridge.backend.community.internal.usage.infrastructure.JdbcUsageRecorder
import com.pawbridge.backend.community.internal.visit.application.VisitIdentity
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.support.JdbcTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/** 이용 기록 저장소를 앱 계정 권한으로 실제 PostgreSQL에 대고 부른다. */
class UsageRecordContractTest : ApiContractTestBase() {
    @Autowired
    @Qualifier("writeJdbc")
    private lateinit var write: JdbcTemplate

    @Autowired
    @Qualifier("writeTransactionManager")
    private lateinit var manager: JdbcTransactionManager

    private val now: Instant = Instant.parse("2026-12-31T05:00:00Z")
    private val identity = VisitIdentity("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=", 180)
    private val person = UsageClient(UsageTraffic.NORMAL, UsageDevice.MOBILE)
    private val robot = UsageClient(UsageTraffic.BOT, null)
    private val pageId = "123e4567-e89b-12d3-a456-426614174000"

    private fun recorderAt(at: Instant, limits: JdbcUsageRecorder.Limits = JdbcUsageRecorder.Limits()) = JdbcUsageRecorder(
        JdbcUsageRecordStore(write, ObjectMapper()),
        identity,
        Clock.fixed(at, ZoneId.of("Asia/Seoul")),
        TransactionTemplate(manager),
        limits,
    )

    private fun search(text: String) =
        UsageItem("SEARCH", "/animals", pageId, searchText = text, detail = mapOf("species" to "DOG", "resultCount" to 42))

    @Test
    fun `검색과 누름을 보냈을 때__기록하면__동물 번호와 조건을 SQL로 바로 꺼낼 수 있게 남는다`() {
        // given
        val cookie = identity.initialize(null, now)!!.value
        val items = listOf(search("푸들 010-1234-5678"), UsageItem("CLICK", "/animals/:id", pageId, 2_000, "call_shelter", "animal", "1187"))

        // when
        recorderAt(now).record(cookie, person, items)

        // then
        assertThat(
            scalar(
                "SELECT concat_ws('|', device, traffic, search_text, detail->>'species', (detail->>'resultCount')::int) " +
                    "FROM pawbridge_community.usage_record WHERE action = 'SEARCH'",
            ),
        ).isEqualTo("MOBILE|NORMAL|푸들 [전화번호]|DOG|42")
        assertThat(
            scalar(
                "SELECT concat_ws('|', name, target_type, target_id::bigint, to_char(occurred_at AT TIME ZONE 'UTC', 'HH24:MI:SS')) " +
                    "FROM pawbridge_community.usage_record WHERE action = 'CLICK'",
            ),
        ).isEqualTo("call_shelter|animal|1187|04:59:58")
        assertThat(count("SELECT count(DISTINCT visitor_hash) FROM pawbridge_community.usage_record")).isOne()
    }

    @Test
    fun `두 방문자의 기록이 있을 때__한 사람이 끄면__그 사람 것만 모두 지운다`() {
        // given
        val leaving = identity.initialize(null, now)!!.value
        val staying = identity.initialize(null, now)!!.value
        recorderAt(now).record(leaving, person, listOf(search("푸들"), search("진도")))
        recorderAt(now.plus(Duration.ofDays(40))).record(leaving, person, listOf(search("말티즈")))
        recorderAt(now).record(staying, person, listOf(search("고양이")))

        // when
        recorderAt(now.plus(Duration.ofDays(41))).forget(leaving)

        // then
        assertThat(scalar("SELECT string_agg(search_text, ',') FROM pawbridge_community.usage_record")).isEqualTo("고양이")
    }

    @Test
    fun `보관 기간 앞뒤의 기록이 있을 때__정리하면__지난 로봇과 지난 기록은 지우고 지난 검색어는 비운다`() {
        // given
        val cookie = identity.initialize(null, now)!!.value
        val day = Duration.ofDays(1)
        recorderAt(now).record(cookie, person, listOf(search("오늘")))
        for ((days, text) in listOf(29L to "29일", 31L to "31일", 364L to "364일", 366L to "366일")) {
            execute(
                "INSERT INTO pawbridge_community.usage_record(occurred_at, visitor_hash, page_id, traffic, action, page, name, search_text) " +
                    "VALUES (?::timestamptz, ?, ?::uuid, 'NORMAL', 'SEARCH', '/animals', ?, ?)",
                now.minus(day.multipliedBy(days)).toString(), "a".repeat(64), pageId, "d$days", text,
            )
        }
        recorderAt(now.minus(day.multipliedBy(6))).record(null, robot, listOf(UsageItem("PAGE_VIEW", "/animals", pageId, name = "bot6")))
        recorderAt(now.minus(day.multipliedBy(8))).record(null, robot, listOf(UsageItem("PAGE_VIEW", "/animals", pageId, name = "bot8")))

        // when
        recorderAt(now).cleanup()

        // then
        assertThat(
            scalar("SELECT string_agg(coalesce(name, '-') || ':' || coalesce(search_text, '없음'), ',' ORDER BY occurred_at) FROM pawbridge_community.usage_record"),
        ).isEqualTo("d364:없음,d31:없음,d29:29일,bot6:없음,-:오늘")
    }

    @Test
    fun `한 방문자의 하루 한도가 찼을 때__기록하면__어제 것은 세지 않고 오늘 것만 막는다`() {
        // given
        val cookie = identity.initialize(null, now.minus(Duration.ofDays(1)))!!.value
        val limits = JdbcUsageRecorder.Limits(visitorDaily = 2)
        recorderAt(now.minus(Duration.ofDays(1)), limits).record(cookie, person, listOf(search("어제1"), search("어제2")))

        // when
        recorderAt(now, limits).record(cookie, person, listOf(search("오늘1"), search("오늘2")))
        recorderAt(now, limits).record(cookie, person, listOf(search("넘침")))

        // then
        assertThat(scalar("SELECT string_agg(search_text, ',' ORDER BY id) FROM pawbridge_community.usage_record"))
            .isEqualTo("어제1,어제2,오늘1,오늘2")
    }
}
