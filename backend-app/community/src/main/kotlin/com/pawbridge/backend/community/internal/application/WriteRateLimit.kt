package com.pawbridge.backend.community.internal.application

import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * 회원 한 명이 글, 댓글, 제보를 쓰는 횟수를 제한한다.
 *
 * 최근 24시간에 쓴 시각을 메모리에 적어 두고 센다. DB에 저장된 글을 세면 글보다 먼저 올라가는 사진을 막지 못한다. 서버가
 * 한 대라 메모리로 충분하며, 서버를 다시 시작하면 처음부터 센다.
 */
class WriteRateLimit(private val clock: Clock) {
    private val recentWrites = HashMap<Writer, MutableList<Instant>>()

    /**
     * 한도 안이면 이번 작성을 적고, 한도를 넘으면 적지 않고 거절한다.
     *
     * 세는 일과 적는 일을 한 요청씩 처리한다. 나눠 처리하면 동시에 온 요청들이 같은 횟수를 보고 함께 통과한다.
     */
    @Synchronized
    fun count(kind: WriteKind, memberId: Long) {
        val now = clock.instant()
        val writer = Writer(kind, memberId)
        val writes = recentWrites[writer] ?: startTracking(writer, now)
        writes.removeIf { it.isOlderThan(DAY, now) }
        val writesInLastMinute = writes.count { !it.isOlderThan(MINUTE, now) }
        if (writesInLastMinute >= kind.perMinute || writes.size >= kind.perDay) {
            throw WriteRateLimitExceededException(kind)
        }
        writes.add(now)
    }

    @Synchronized
    internal fun trackedWriters(): Int = recentWrites.size

    /** 기록은 회원이 늘 때만 커지므로, 그때 하루가 지난 회원의 기록을 지운다. */
    private fun startTracking(writer: Writer, now: Instant): MutableList<Instant> {
        recentWrites.values.removeIf { writes -> writes.all { it.isOlderThan(DAY, now) } }
        return ArrayList<Instant>().also { recentWrites[writer] = it }
    }

    private fun Instant.isOlderThan(age: Duration, now: Instant): Boolean = !now.isBefore(plus(age))

    private data class Writer(val kind: WriteKind, val memberId: Long)

    private companion object {
        private val MINUTE: Duration = Duration.ofMinutes(1)
        private val DAY: Duration = Duration.ofDays(1)
    }
}
