package com.pawbridge.backend.community.internal.usage.application

import com.pawbridge.backend.community.internal.usage.infrastructure.JdbcUsageRecorder
import com.pawbridge.backend.community.internal.visit.application.VisitCollectionRejectedException
import com.pawbridge.backend.community.internal.visit.application.VisitIdentity
import com.pawbridge.backend.community.internal.visit.application.VisitIdentityTest
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.transaction.support.TransactionOperations
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

class UsageRecorderTest {
    private val now = Instant.parse("2026-12-31T05:00:00Z")
    private val store = mockk<UsageRecordStore>()
    private val cookies = VisitIdentity(VisitIdentityTest.KEY, 180)
    private val person = UsageClient(UsageTraffic.NORMAL, UsageDevice.MOBILE)
    private val cookie = cookies.initialize(null, now)!!.value
    private val items = listOf(
        UsageItem("PAGE_VIEW", "/animals", "123e4567-e89b-12d3-a456-426614174000"),
        UsageItem("CLICK", "/animals", "123e4567-e89b-12d3-a456-426614174000", name = "search"),
    )

    @BeforeEach
    fun setup() {
        justRun { store.insert(any(), any(), any()) }
        every { store.countSince(any(), any()) } returns 0
    }

    private fun recorder(at: Instant = now, limits: JdbcUsageRecorder.Limits = JdbcUsageRecorder.Limits()): UsageRecorder =
        JdbcUsageRecorder(store, cookies, Clock.fixed(at, ZoneId.of("Asia/Seoul")), TransactionOperations.withoutTransaction(), limits)

    @Test
    fun `같은 쿠키로 다른 날 다시 왔을 때__기록하면__같은 방문자로 남고 쿠키의 번호는 저장하지 않는다`() {
        // given
        val hashes = mutableListOf<String?>()
        justRun { store.insert(captureNullable(hashes), any(), any()) }

        // when
        recorder().record(cookie, person, items)
        recorder(now.plus(Duration.ofDays(100))).record(cookie, person, items)

        // then
        assertThat(hashes).hasSize(2)
        assertThat(hashes[0]).matches("[0-9a-f]{64}").isEqualTo(hashes[1])
        assertThat(cookie).doesNotContain(hashes[0])
    }

    @Test
    fun `쿠키가 없거나 기간이 지났을 때__기록하면__저장하지 않고 쿠키 초기화를 요구한다`() {
        // given
        val expired = recorder(now.plus(Duration.ofDays(180)))

        // when
        val missing = assertThatThrownBy { recorder().record(null, person, items) }
        val late = assertThatThrownBy { expired.record(cookie, person, items) }

        // then
        missing.isInstanceOf(VisitCollectionRejectedException::class.java)
        late.isInstanceOf(VisitCollectionRejectedException::class.java)
        verify(exactly = 0) { store.insert(any(), any(), any()) }
    }

    @Test
    fun `이름을 밝힌 로봇일 때__기록하면__쿠키 없이도 방문자 번호를 비운 채 로봇으로 남긴다`() {
        // given
        val robot = UsageClient(UsageTraffic.BOT, UsageDevice.DESKTOP)

        // when
        recorder().record(null, robot, items)

        // then
        verify(exactly = 1) { store.insert(null, robot, match { it.size == 2 }) }
    }

    @Test
    fun `잘못된 줄이 섞여 있을 때__기록하면__그 줄만 빼고 저장하고 남는 것이 없으면 저장하지 않는다`() {
        // given
        val saved = slot<List<UsageRecord>>()
        justRun { store.insert(any(), any(), capture(saved)) }

        // when
        recorder().record(cookie, person, items + UsageItem("SCROLL", "/animals", "x"))
        recorder().record(cookie, person, listOf(UsageItem("SCROLL", "/animals", "x")))

        // then
        assertThat(saved.captured.map { it.action }).containsExactly(UsageAction.PAGE_VIEW, UsageAction.CLICK)
        verify(exactly = 1) { store.insert(any(), any(), any()) }
    }

    @Test
    fun `한 방문자나 하루 전체 한도에 닿았을 때__기록하면__조용히 버리고 날이 바뀌면 다시 받는다`() {
        // given
        val visitorLimit = JdbcUsageRecorder.Limits(visitorDaily = 10)
        val clock = mockk<Clock>()
        every { clock.zone } returns ZoneId.of("Asia/Seoul")
        every { clock.instant() } returns now
        val total = JdbcUsageRecorder(store, cookies, clock, TransactionOperations.withoutTransaction(), JdbcUsageRecorder.Limits(totalDaily = 3))
        every { store.countSince(any(), Instant.parse("2026-12-30T15:00:00Z")) } returns 9

        // when
        recorder(limits = visitorLimit).record(cookie, person, items)

        // then
        verify(exactly = 0) { store.insert(any(), any(), any()) }

        // when
        total.record(cookie, person, items)
        total.record(cookie, person, items)

        // then
        verify(exactly = 1) { store.insert(any(), any(), any()) }

        // when
        every { clock.instant() } returns now.plus(Duration.ofDays(1))
        total.record(cookie, person, items)

        // then
        verify(exactly = 2) { store.insert(any(), any(), any()) }
    }

    @Test
    fun `저장소가 고장났거나 이미 바쁠 때__기록하면__예외 없이 버린다`() {
        // given
        every { store.insert(any(), any(), any()) } throws DataAccessResourceFailureException("synthetic-private-sql")

        // when
        recorder().record(cookie, person, items)
        recorder(limits = JdbcUsageRecorder.Limits(concurrent = 0)).record(cookie, person, items)

        // then
        verify(exactly = 1) { store.insert(any(), any(), any()) }
    }

    @Test
    fun `이용 기록을 끌 때__지우면__그 방문자 기록만 지우고 실패하면 숨기지 않는다`() {
        // given
        val stored = mutableListOf<String?>()
        justRun { store.insert(captureNullable(stored), any(), any()) }
        recorder().record(cookie, person, items)
        val deleted = mutableListOf<String>()
        every { store.deleteVisitor(capture(deleted)) } returns 2

        // when
        recorder().forget(cookie)
        recorder().forget(null)

        // then
        assertThat(deleted).containsExactly(stored.single())

        // when
        every { store.deleteVisitor(any()) } throws DataAccessResourceFailureException("down")
        val thrown = assertThatThrownBy { recorder().forget(cookie) }

        // then
        thrown.isInstanceOf(DataAccessResourceFailureException::class.java)
    }

    @Test
    fun `보관 기간이 지난 기록이 있을 때__정리하면__로봇은 7일, 검색어는 30일, 나머지는 365일을 기준으로 지운다`() {
        // given
        every { store.deleteMachinesBefore(any()) } returns 0
        every { store.clearSearchTextBefore(any()) } returns 0
        every { store.deleteBefore(any()) } returns 0

        // when
        recorder().cleanup()

        // then
        verify(exactly = 1) { store.deleteMachinesBefore(now.minus(Duration.ofDays(7))) }
        verify(exactly = 1) { store.clearSearchTextBefore(now.minus(Duration.ofDays(30))) }
        verify(exactly = 1) { store.deleteBefore(now.minus(Duration.ofDays(365))) }
    }
}
