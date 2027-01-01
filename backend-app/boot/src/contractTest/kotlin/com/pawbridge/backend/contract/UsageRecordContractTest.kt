package com.pawbridge.backend.contract

import com.fasterxml.jackson.databind.ObjectMapper
import com.pawbridge.backend.community.internal.usage.application.UsageClient
import com.pawbridge.backend.community.internal.usage.application.UsageDevice
import com.pawbridge.backend.community.internal.usage.application.UsageItem
import com.pawbridge.backend.community.internal.usage.application.UsageTraffic
import com.pawbridge.backend.community.internal.usage.infrastructure.JdbcUsageRecordStore
import com.pawbridge.backend.community.internal.usage.infrastructure.JdbcUsageRecorder
import com.pawbridge.backend.community.internal.visit.application.VisitIdentity
import com.pawbridge.backend.user.api.ContactMemberQuery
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

    @Autowired
    private lateinit var members: ContactMemberQuery

    private val now: Instant = Instant.parse("2026-12-31T05:00:00Z")
    private val identity = VisitIdentity("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=", 180)
    private val person = UsageClient(UsageTraffic.NORMAL, UsageDevice.MOBILE)
    private val robot = UsageClient(UsageTraffic.BOT, null)
    private val pageId = "123e4567-e89b-12d3-a456-426614174000"

    private fun recorderAt(at: Instant, limits: JdbcUsageRecorder.Limits = JdbcUsageRecorder.Limits()) = JdbcUsageRecorder(
        JdbcUsageRecordStore(write, ObjectMapper()),
        identity,
        members,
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
    fun `로그인한 회원과 없는 회원이 보냈을 때__기록하면__있는 회원의 번호만 남는다`() {
        // given
        val member = 9_987_001L
        seedUser(member, "usage-synthetic")
        val cookie = identity.initialize(null, now)!!.value

        // when
        for (id in listOf(member, member + 1)) {
            recorderAt(now).record(cookie, UsageClient(UsageTraffic.NORMAL, UsageDevice.MOBILE, id), listOf(search("푸들")))
        }

        // then
        assertThat(scalar("SELECT string_agg(coalesce(member_id::text, '없음'), ',' ORDER BY id) FROM pawbridge_community.usage_record"))
            .isEqualTo("$member,없음")
    }

    @Test
    fun `보관 기간 앞뒤의 기록이 있을 때__정리하면__사람, 로봇, 검색어 모두 365일이 지난 것만 지운다`() {
        // given
        val day = Duration.ofDays(1)
        for (days in listOf(364L, 366L)) {
            val then = now.minus(day.multipliedBy(days))
            recorderAt(then).record(identity.initialize(null, then)!!.value, person, listOf(search("검색$days")))
            recorderAt(then).record(null, robot, listOf(UsageItem("PAGE_VIEW", "/animals", pageId, name = "bot$days")))
        }

        // when
        recorderAt(now).cleanup()

        // then
        assertThat(scalar("SELECT string_agg(coalesce(search_text, name, '비움'), ',' ORDER BY id) FROM pawbridge_community.usage_record"))
            .isEqualTo("검색364,bot364")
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
