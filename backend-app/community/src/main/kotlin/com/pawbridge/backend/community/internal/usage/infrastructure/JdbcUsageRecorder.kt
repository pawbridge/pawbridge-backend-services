package com.pawbridge.backend.community.internal.usage.infrastructure

import com.pawbridge.backend.community.internal.usage.application.UsageClient
import com.pawbridge.backend.community.internal.usage.application.UsageItem
import com.pawbridge.backend.community.internal.usage.application.UsageRecord
import com.pawbridge.backend.community.internal.usage.application.UsageRecordPolicy
import com.pawbridge.backend.community.internal.usage.application.UsageRecordStore
import com.pawbridge.backend.community.internal.usage.application.UsageRecorder
import com.pawbridge.backend.community.internal.usage.application.UsageTraffic
import com.pawbridge.backend.community.internal.visit.application.VisitCollectionRejectedException
import com.pawbridge.backend.community.internal.visit.application.VisitIdentity
import com.pawbridge.backend.user.api.ContactMemberQuery
import org.slf4j.LoggerFactory
import org.springframework.transaction.support.TransactionOperations
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.util.concurrent.Semaphore

/**
 * 이용 기록이 사이트를 멈추지 않게 하는 것이 먼저다. 서비스와 같은 연결을 나눠 쓰므로 동시에 몇 건만 저장하고,
 * 바쁘거나 한도를 넘거나 저장에 실패하면 기록을 버린다.
 */
class JdbcUsageRecorder(
    private val store: UsageRecordStore,
    private val cookies: VisitIdentity,
    private val members: ContactMemberQuery,
    private val clock: Clock,
    private val transactions: TransactionOperations,
    private val limits: Limits = Limits(),
) : UsageRecorder {
    /**
     * 하루 한도는 누군가 이 공개 주소로 디스크를 채우는 것을 막는다. 전체 한도와 로봇 한도는 서버 한 대가 켜진 동안의 값이다.
     * 로봇이라고 밝히면 쿠키가 없어도 되므로 몫을 따로 둬서, 로봇이 몰려도 사람의 기록은 남는다.
     */
    data class Limits(val concurrent: Int = 2, val visitorDaily: Int = 2_000, val totalDaily: Int = 100_000, val botDaily: Int = 20_000)

    private val permits = Semaphore(limits.concurrent)
    private val people = Quota(limits.totalDaily)
    private val bots = Quota(limits.botDaily)

    override fun record(cookie: String?, client: UsageClient, items: List<UsageItem>) {
        val visitor = if (client.traffic == UsageTraffic.BOT) null else hash(cookie) ?: throw cookieRequired()
        val now = clock.instant()
        val records = items.mapNotNull { UsageRecordPolicy.accept(it, now) }
        if (records.isEmpty() || !permits.tryAcquire()) {
            return
        }
        try {
            save(visitor, client.copy(memberId = if (visitor == null) null else activeMember(client.memberId)), records)
        } catch (failure: RuntimeException) {
            log.warn("Usage records were not saved ({})", failure.javaClass.simpleName)
        } finally {
            permits.release()
        }
    }

    override fun cleanup() {
        transactions.executeWithoutResult { store.deleteBefore(clock.instant().minus(RETENTION)) }
    }

    private fun save(visitor: String?, client: UsageClient, records: List<UsageRecord>) {
        val today = LocalDate.ofInstant(clock.instant(), VisitIdentity.ZONE)
        val quota = if (visitor == null) bots else people
        if (!quota.reserve(today, records.size)) {
            return
        }
        var saved = false
        try {
            transactions.executeWithoutResult {
                val used = visitor?.let { store.countSince(it, today.atStartOfDay(VisitIdentity.ZONE).toInstant()) } ?: 0
                if (used + records.size <= limits.visitorDaily) {
                    store.insert(visitor, client, records)
                    saved = true
                }
            }
        } catch (failure: RuntimeException) {
            saved = false
            throw failure
        } finally {
            if (!saved) {
                quota.release(today, records.size)
            }
        }
    }

    /** 하루에 저장한 줄 수. 저장하지 못한 줄은 돌려줘서, 버려지는 요청만으로 다른 사람의 몫이 닳지 않게 한다. */
    private class Quota(private val limit: Int) {
        private var day: LocalDate? = null
        private var used = 0

        @Synchronized
        fun reserve(today: LocalDate, size: Int): Boolean {
            if (today != day) {
                day = today
                used = 0
            }
            if (used + size > limit) {
                return false
            }
            used += size
            return true
        }

        @Synchronized
        fun release(reservedOn: LocalDate, size: Int) {
            if (reservedOn == day) {
                used -= size
            }
        }
    }

    /** 탈퇴 중이거나 없는 회원의 토큰으로 온 기록에는 번호를 남기지 않는다. 지운 번호가 뒤늦게 다시 생기지 않게 한다. */
    private fun activeMember(memberId: Long?): Long? = memberId?.takeIf { members.get(it).active }

    private fun hash(cookie: String?): String? =
        cookies.identity(cookie, cookies.day(clock.instant()))?.let(cookies::visitorHash)

    private fun cookieRequired() = VisitCollectionRejectedException(VisitCollectionRejectedException.Reason.COOKIE)

    private companion object {
        private val log = LoggerFactory.getLogger(JdbcUsageRecorder::class.java)
        private val RETENTION = Duration.ofDays(365)
    }
}
