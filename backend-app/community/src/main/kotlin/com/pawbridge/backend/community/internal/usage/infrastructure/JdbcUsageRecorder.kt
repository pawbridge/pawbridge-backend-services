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
import org.slf4j.LoggerFactory
import org.springframework.transaction.support.TransactionOperations
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.util.concurrent.Semaphore

/**
 * 이용 기록이 사이트를 멈추지 않게 하는 것이 먼저다. 서비스와 같은 연결을 나눠 쓰므로 동시에 몇 건만 저장하고,
 * 바쁘거나 한도를 넘거나 저장에 실패하면 기록을 버린다. 끄기(기록 삭제)만은 실패를 숨기지 않는다.
 */
class JdbcUsageRecorder(
    private val store: UsageRecordStore,
    private val cookies: VisitIdentity,
    private val clock: Clock,
    private val transactions: TransactionOperations,
    private val limits: Limits = Limits(),
) : UsageRecorder {
    /** 하루 한도는 누군가 이 공개 주소로 디스크를 채우는 것을 막는다. 전체 한도는 서버 한 대가 켜진 동안의 값이다. */
    data class Limits(val concurrent: Int = 2, val visitorDaily: Int = 2_000, val totalDaily: Int = 100_000)

    private val permits = Semaphore(limits.concurrent)
    private var countedDay: LocalDate? = null
    private var counted = 0

    override fun record(cookie: String?, client: UsageClient, items: List<UsageItem>) {
        val visitor = if (client.traffic == UsageTraffic.BOT) null else hash(cookie) ?: throw cookieRequired()
        val now = clock.instant()
        val records = items.mapNotNull { UsageRecordPolicy.accept(it, now) }
        if (records.isEmpty() || !permits.tryAcquire()) {
            return
        }
        try {
            save(visitor, client, records)
        } catch (failure: RuntimeException) {
            log.warn("Usage records were not saved ({})", failure.javaClass.simpleName)
        } finally {
            permits.release()
        }
    }

    override fun forget(cookie: String?) {
        val visitor = hash(cookie) ?: return
        transactions.executeWithoutResult { store.deleteVisitor(visitor) }
    }

    override fun cleanup() {
        val now = clock.instant()
        transactions.executeWithoutResult { store.deleteMachinesBefore(now.minus(MACHINE_RETENTION)) }
        transactions.executeWithoutResult { store.clearSearchTextBefore(now.minus(SEARCH_TEXT_RETENTION)) }
        transactions.executeWithoutResult { store.deleteBefore(now.minus(RETENTION)) }
    }

    private fun save(visitor: String?, client: UsageClient, records: List<UsageRecord>) {
        val today = LocalDate.ofInstant(clock.instant(), VisitIdentity.ZONE)
        if (!reserve(today, records.size)) {
            return
        }
        transactions.executeWithoutResult {
            val used = visitor?.let { store.countSince(it, today.atStartOfDay(VisitIdentity.ZONE).toInstant()) } ?: 0
            if (used + records.size <= limits.visitorDaily) {
                store.insert(visitor, client, records)
            }
        }
    }

    @Synchronized
    private fun reserve(today: LocalDate, size: Int): Boolean {
        if (today != countedDay) {
            countedDay = today
            counted = 0
        }
        if (counted + size > limits.totalDaily) {
            return false
        }
        counted += size
        return true
    }

    private fun hash(cookie: String?): String? =
        cookies.identity(cookie, cookies.day(clock.instant()))?.let(cookies::visitorHash)

    private fun cookieRequired() = VisitCollectionRejectedException(VisitCollectionRejectedException.Reason.COOKIE)

    private companion object {
        private val log = LoggerFactory.getLogger(JdbcUsageRecorder::class.java)
        private val MACHINE_RETENTION = Duration.ofDays(7)
        private val SEARCH_TEXT_RETENTION = Duration.ofDays(30)
        private val RETENTION = Duration.ofDays(365)
    }
}
