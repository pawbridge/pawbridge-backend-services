package com.pawbridge.backend.user.internal.login.application

import org.slf4j.LoggerFactory
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Counts failed local logins in memory and says when to refuse the next one before the password is checked.
 *
 * | count      | limit                      | lock                                                     |
 * |------------|----------------------------|----------------------------------------------------------|
 * | email + IP | from the 5th failure       | 1, 2, 4, 8, then 15 minutes; cleared by a success         |
 * | IP         | 10 failures in 10 minutes  | 10 minutes, whichever emails it tried                    |
 * | all        | 120 failures in a minute   | 1 minute for every login                                 |
 *
 * - Email + IP, not email alone: someone failing on purpose from their own address cannot lock the owner out.
 * - All: each refusal skips a bcrypt check (about 50 ms of CPU), so an attack from many addresses takes bounded CPU.
 *   It also bounds what is kept: at most 120 failures a minute, kept an hour (email + IP) or ten minutes (IP).
 * - An attempt runs from [begin] until [failed], [succeeded] or [released]. Running attempts count against every
 *   limit, so requests sent at the same moment cannot all pass before the first of them fails.
 *
 * An IPv6 caller is counted by its /64 network, which one home or server usually holds whole; counting each address
 * would let it pass every IP limit by changing the last 64 bits.
 *
 * Keys are HMAC-SHA256 digests under a key made at start: no raw email or IP is kept, the short key prefix in the logs
 * cannot be turned back into an address by hashing every IPv4 address, and a long email takes no more memory.
 * Refused requests and attempts that end without a failure leave nothing behind. One server, so memory is enough;
 * a restart starts over.
 */
class LocalLoginAttempts(
    private val clock: Clock,
    maxEmailIpCounts: Int = MAX_EMAIL_IP_COUNTS,
    maxIpCounts: Int = MAX_IP_COUNTS,
) {
    sealed interface Decision {
        data object Allowed : Decision

        data class Blocked(val retryAfter: Duration) : Decision
    }

    private val emailIpCounts = LeastRecentlyUsed<EmailIpCount>(maxEmailIpCounts)
    private val ipCounts = LeastRecentlyUsed<WindowCount>(maxIpCounts)
    private val allCount = WindowCount(ALL_LIMIT, ALL_WINDOW, ALL_LOCK, start = Instant.MIN)
    private val keySecret = SecretKeySpec(ByteArray(32).also { SecureRandom().nextBytes(it) }, HMAC)
    private var nextSweep: Instant = Instant.MIN

    @Synchronized
    fun begin(email: String?, ip: String): Decision {
        val now = clock.instant()
        sweepExpired(now)
        allCount.moveWindowOn(now)
        val emailIp = emailIpCounts.current(emailIpKey(email, ip), now)
        val byIp = ipCounts.current(ipKey(ip), now)

        val lockedUntil = listOfNotNull(allCount.lockedUntil, byIp?.lockedUntil, emailIp?.lockedUntil).max()
        if (lockedUntil.isAfter(now)) {
            return Decision.Blocked(Duration.between(now, lockedUntil))
        }
        if (allCount.reachedLimit() || byIp?.reachedLimit() == true || emailIp?.reachedLimit() == true) {
            return Decision.Blocked(WAIT_FOR_RUNNING)
        }

        allCount.running++
        (byIp ?: newIpCount(ip, now)).running++
        (emailIp ?: newEmailIpCount(email, ip, now)).running++
        return Decision.Allowed
    }

    @Synchronized
    fun failed(email: String?, ip: String) {
        val now = clock.instant()
        end(email, ip)
        if (allCount.fail(now)) {
            log.warn("Local login locked for all: {} failures within {}", ALL_LIMIT, ALL_WINDOW)
        }
        val ipKey = ipKey(ip)
        if ((ipCounts[ipKey] ?: newIpCount(ip, now)).fail(now)) {
            log.warn("Local login locked for ip {}: {} failures within {}", ipKey.take(LOG_KEY), IP_LIMIT, IP_WINDOW)
        }
        val emailIpKey = emailIpKey(email, ip)
        val emailIp = emailIpCounts[emailIpKey] ?: newEmailIpCount(email, ip, now)
        emailIp.fail(now)?.let { lock ->
            log.warn("Local login locked for email+ip {}: failure {}, {}", emailIpKey.take(LOG_KEY), emailIp.failures, lock)
        }
    }

    @Synchronized
    fun succeeded(email: String?, ip: String) {
        end(email, ip)
        val key = emailIpKey(email, ip)
        if (emailIpCounts[key]?.running == 0) {
            emailIpCounts.remove(key)
        }
    }

    /** The attempt ended without a verdict on the credentials, such as a failing account lookup. */
    @Synchronized
    fun released(email: String?, ip: String) {
        end(email, ip)
    }

    @Synchronized
    internal fun entries(): Int = emailIpCounts.size + ipCounts.size

    private fun end(email: String?, ip: String) {
        allCount.endRunning()
        ipCounts.endRunning(ipKey(ip))
        emailIpCounts.endRunning(emailIpKey(email, ip))
    }

    /**
     * Frees the memory of counts that ran out, at most once a second: the counts a request uses are checked on their own
     * (see LeastRecentlyUsed.current), so a refused flood does not walk both tables under the lock every time.
     * An attempt still running on a dropped count ends without finding it; a failure then starts a new count.
     */
    private fun sweepExpired(now: Instant) {
        if (now.isBefore(nextSweep)) return
        nextSweep = now.plus(SWEEP_EVERY)
        emailIpCounts.values.removeIf { it.expiredAt(now) }
        ipCounts.values.removeIf { it.expiredAt(now) }
    }

    private fun emailIpKey(email: String?, ip: String): String =
        digest("email+ip\u0000" + (email ?: "").lowercase(Locale.ROOT) + "\u0000" + network(ip))

    private fun ipKey(ip: String): String = digest("ip\u0000" + network(ip))

    private fun digest(value: String): String {
        val mac = Mac.getInstance(HMAC)
        mac.init(keySecret)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(value.toByteArray(StandardCharsets.UTF_8)))
    }

    private fun newIpCount(ip: String, now: Instant): WindowCount =
        WindowCount(IP_LIMIT, IP_WINDOW, IP_LOCK, start = now).also { ipCounts[ipKey(ip)] = it }

    private fun newEmailIpCount(email: String?, ip: String, now: Instant): EmailIpCount =
        EmailIpCount(lastFailure = now).also { emailIpCounts[emailIpKey(email, ip)] = it }

    /** Failures and attempts still running for one key, and when its lock ends. */
    private abstract class AttemptCount(val limit: Int) {
        var failures = 0
        var running = 0
        var lockedUntil: Instant = Instant.MIN

        abstract fun expiresAt(): Instant

        fun expiredAt(now: Instant): Boolean = !now.isBefore(expiresAt())

        /** Failures and running attempts reach the limit. Past the limit this lets one attempt run at a time. */
        fun reachedLimit(): Boolean = running > 0 && failures + running >= limit

        fun endRunning() {
            running = maxOf(0, running - 1)
        }
    }

    /** Email + IP: each failure from the limit on locks twice as long, up to the longest lock. */
    private class EmailIpCount(var lastFailure: Instant) : AttemptCount(EMAIL_IP_LIMIT) {
        override fun expiresAt(): Instant = lastFailure.plus(EMAIL_IP_KEPT)

        /** Returns the lock this failure set, if any. */
        fun fail(now: Instant): Duration? {
            failures++
            lastFailure = now
            if (failures < limit) return null
            val doublings = minOf(failures - limit, MAX_DOUBLINGS)
            val lock = minOf(EMAIL_IP_FIRST_LOCK.multipliedBy(1L shl doublings), EMAIL_IP_LONGEST_LOCK)
            lockedUntil = now.plus(lock)
            return lock
        }
    }

    /** IP and all: failures in a fixed window; reaching the limit locks for a set time and starts a new window. */
    private class WindowCount(
        limit: Int,
        private val window: Duration,
        private val lock: Duration,
        start: Instant,
    ) : AttemptCount(limit) {
        private var windowStart: Instant = start

        override fun expiresAt(): Instant = maxOf(windowStart.plus(window), lockedUntil)

        /** Failures of a window that ended no longer count. */
        fun moveWindowOn(now: Instant) {
            if (!now.isBefore(windowStart.plus(window))) {
                windowStart = now
                failures = 0
            }
        }

        /** Returns whether this failure set the lock. */
        fun fail(now: Instant): Boolean {
            moveWindowOn(now)
            failures++
            if (failures < limit) return false
            lockedUntil = now.plus(lock)
            // The failures are spent on this lock. Left in place they would hold every later attempt to one at a time
            // (see reachedLimit) until the next failure moved the window on.
            windowStart = now
            failures = 0
            return true
        }
    }

    /** Past the bound, the count least recently begun or failed goes first. */
    private class LeastRecentlyUsed<V : AttemptCount>(private val bound: Int) :
        LinkedHashMap<String, V>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, V>): Boolean = size > bound

        /** The count of the key, or null once it ran out; a count that ran out is dropped. */
        fun current(key: String, now: Instant): V? {
            val count = this[key] ?: return null
            if (!count.expiredAt(now)) return count
            remove(key)
            return null
        }

        /** Ends one running attempt and drops the count when nothing is left in it. */
        fun endRunning(key: String) {
            val count = this[key] ?: return
            count.endRunning()
            if (count.running == 0 && count.failures == 0) {
                remove(key)
            }
        }
    }

    companion object {
        // At most 120 failures a minute pass the limit for all. Each leaves an email + IP count for an hour and an
        // IP count for ten minutes, so an attack keeps at most 7,200 and 1,200; the bounds leave room above that.
        const val MAX_EMAIL_IP_COUNTS = 8_000
        const val MAX_IP_COUNTS = 2_000

        private const val EMAIL_IP_LIMIT = 5
        private val EMAIL_IP_FIRST_LOCK: Duration = Duration.ofMinutes(1)
        private val EMAIL_IP_LONGEST_LOCK: Duration = Duration.ofMinutes(15)
        private const val MAX_DOUBLINGS = 4
        private val EMAIL_IP_KEPT: Duration = Duration.ofHours(1)
        private const val IP_LIMIT = 10
        private val IP_WINDOW: Duration = Duration.ofMinutes(10)
        private val IP_LOCK: Duration = Duration.ofMinutes(10)
        private const val ALL_LIMIT = 120
        private val ALL_WINDOW: Duration = Duration.ofMinutes(1)
        private val ALL_LOCK: Duration = Duration.ofMinutes(1)

        // Refused because other attempts are still running; they end within a bcrypt check.
        private val WAIT_FOR_RUNNING: Duration = Duration.ofSeconds(1)
        private val SWEEP_EVERY: Duration = Duration.ofSeconds(1)
        private const val LOG_KEY = 8
        private const val HMAC = "HmacSHA256"
        private val IPV6_TEXT = Regex("[0-9a-f:]+")

        private val log = LoggerFactory.getLogger(LocalLoginAttempts::class.java)

        /** The /64 network of an IPv6 address, written one way; any other text as it is. */
        private fun network(ip: String): String = ipv6Network(ip) ?: ip

        /**
         * Parsed by hand: InetAddress.getByName falls back to a DNS lookup for text it cannot read as an address.
         * Addresses with an IPv4 tail (::ffff:192.0.2.1) are left as they are.
         */
        private fun ipv6Network(ip: String): String? {
            val address = ip.substringBefore('%').lowercase(Locale.ROOT)
            if (!IPV6_TEXT.matches(address) || address.count { it == ':' } < 2) return null
            val halves = address.split("::")
            if (halves.size > 2) return null
            val head = halves[0].split(':').filter { it.isNotEmpty() }
            val tail = halves.getOrNull(1)?.split(':')?.filter { it.isNotEmpty() } ?: emptyList()
            val zeros = if (halves.size == 2) 8 - head.size - tail.size else 0
            val groups = head + List(maxOf(zeros, 0)) { "0" } + tail
            if (groups.size != 8 || groups.any { it.length > 4 }) return null
            return groups.take(4).joinToString(":") { it.toInt(16).toString(16) } + "::/64"
        }
    }
}
