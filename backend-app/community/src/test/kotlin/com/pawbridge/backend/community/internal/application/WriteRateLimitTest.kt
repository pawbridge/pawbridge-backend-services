package com.pawbridge.backend.community.internal.application

import com.pawbridge.backend.community.internal.application.WriteKind.COMMENT
import com.pawbridge.backend.community.internal.application.WriteKind.POST
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class WriteRateLimitTest {
    private val clock = MovableClock()
    private val limit = WriteRateLimit(clock)

    @ParameterizedTest
    @CsvSource(
        "POST, 5, POST_RATE_LIMITED, 글 작성과 사진 교체는 1분에 5번",
        "COMMENT, 10, COMMENT_RATE_LIMITED, 댓글 작성은 1분에 10번",
        "REPORT, 5, REPORT_RATE_LIMITED, 제보 작성은 1분에 5번",
    )
    fun `1분 한도를 채웠을 때__또 쓰면__429로 거절하고 한도를 알려 준다`(
        kind: WriteKind,
        perMinute: Int,
        errorCode: String,
        messageStart: String,
    ) {
        // given
        repeat(perMinute) { limit.count(kind, MEMBER) }

        // when
        val refused = assertThrows(WriteRateLimitExceededException::class.java) { limit.count(kind, MEMBER) }

        // then
        assertEquals(429, refused.status)
        assertEquals(errorCode, refused.errorCode)
        assertEquals(messageStart, refused.message.substringBefore(","))
    }

    @Test
    fun `1분 한도를 채우고 거절도 당했을 때__처음 쓴 지 1분이 되면__거절된 횟수는 빼고 다시 쓸 수 있다`() {
        // given
        repeat(5) { limit.count(POST, MEMBER) }
        clock.move(Duration.ofSeconds(60).minusNanos(1))
        repeat(5) { assertRefused(POST, MEMBER) }

        // when
        clock.move(Duration.ofNanos(1))

        // then
        assertAllowed(POST, MEMBER)
    }

    @ParameterizedTest
    @CsvSource("POST, 20", "COMMENT, 100", "REPORT, 20")
    fun `1분 한도를 지키며 하루 한도를 채웠을 때__또 쓰면__처음 쓴 지 24시간이 될 때까지 거절한다`(
        kind: WriteKind,
        perDay: Int,
    ) {
        // given
        repeat(perDay) {
            limit.count(kind, MEMBER)
            clock.move(Duration.ofMinutes(1))
        }

        // when
        // then
        assertRefused(kind, MEMBER)
        clock.move(Duration.ofDays(1).minusMinutes(perDay.toLong()).minusNanos(1))
        assertRefused(kind, MEMBER)
        clock.move(Duration.ofNanos(1))
        assertAllowed(kind, MEMBER)
    }

    @Test
    fun `댓글 한도를 채웠을 때__글을 쓰거나 다른 회원이 댓글을 쓰면__따로 세므로 쓸 수 있다`() {
        // given
        repeat(10) { limit.count(COMMENT, MEMBER) }

        // when
        // then
        assertAllowed(POST, MEMBER)
        assertAllowed(COMMENT, OTHER_MEMBER)
        assertRefused(COMMENT, MEMBER)
    }

    @ParameterizedTest
    @EnumSource(WriteKind::class)
    fun `한 회원이 동시에 여러 번 쓸 때__한꺼번에 보내면__한도만큼만 통과한다`(kind: WriteKind) {
        // given
        val threads = 50
        val start = CountDownLatch(1)
        val allowed = AtomicInteger()
        val pool = Executors.newFixedThreadPool(threads)
        repeat(threads) {
            pool.execute {
                start.await()
                try {
                    limit.count(kind, MEMBER)
                    allowed.incrementAndGet()
                } catch (refused: WriteRateLimitExceededException) {
                    // 한도를 넘은 요청
                }
            }
        }

        // when
        start.countDown()
        pool.shutdown()

        // then
        assertEquals(true, pool.awaitTermination(10, TimeUnit.SECONDS))
        assertEquals(kind.perMinute, allowed.get())
    }

    @Test
    fun `하루가 지난 기록이 있을 때__처음 쓰는 회원이 오면__지난 기록만 지워 메모리가 계속 늘지 않는다`() {
        // given
        limit.count(POST, 1L)
        clock.move(Duration.ofHours(1))
        limit.count(COMMENT, 2L)
        assertEquals(2, limit.trackedWriters())

        // when
        clock.move(Duration.ofHours(23))
        limit.count(POST, 3L)

        // then
        assertEquals(2, limit.trackedWriters())
    }

    private fun assertAllowed(kind: WriteKind, memberId: Long) {
        assertDoesNotThrow { limit.count(kind, memberId) }
    }

    private fun assertRefused(kind: WriteKind, memberId: Long) {
        assertThrows(WriteRateLimitExceededException::class.java) { limit.count(kind, memberId) }
    }

    private class MovableClock : Clock() {
        private var now: Instant = Instant.parse("2026-12-30T00:00:00Z")

        fun move(by: Duration) {
            now = now.plus(by)
        }

        override fun instant(): Instant = now

        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = throw UnsupportedOperationException()
    }

    private companion object {
        private const val MEMBER = 7L
        private const val OTHER_MEMBER = 8L
    }
}
