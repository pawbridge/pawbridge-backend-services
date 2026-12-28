package com.pawbridge.backend.user.internal.login.application

import org.slf4j.LoggerFactory
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.Locale

/**
 * Counts failed local logins in memory and says when to refuse the next one before the password is checked.
 *
 * - email + IP: from the 5th failure each failure locks for 1, 2, 4, 8 and then 15 minutes; a success clears it.
 *   The count is kept for an hour after the last failure. A different IP is not locked, so someone failing on purpose
 *   from their own address cannot keep the owner of the email out.
 * - IP: 10 failures in a 10-minute window lock that IP for 10 minutes, whichever emails it tried.
 * - all: 120 failures in a minute refuse every login for a minute. Each refused request skips a bcrypt check
 *   (about 50 ms of CPU), so this bounds the CPU an attack from many addresses can take, and with it the entries
 *   kept here: at most 120 a minute, held an hour (email + IP) or ten minutes (IP).
 *
 * An attempt counts from [begin] until it ends in [failed], [succeeded] or [released]. Attempts still running
 * count against each limit, so requests sent at the same moment cannot all pass the check before any of them
 * has failed: no more start than the limit allows, and past a limit only one runs at a time.
 *
 * Keys are SHA-256 digests, so a long or odd email takes no more memory and no raw email or IP is kept.
 * Refused requests make no entries, and an attempt that ends without a failure leaves none. The single server
 * keeps the counts in memory and starts again from zero after a restart.
 */
class LocalLoginAttempts(
    private val clock: Clock,
    private val maxEntries: Int = MAX_ENTRIES,
) {
    sealed interface Decision {
        data object Allowed : Decision

        data class Blocked(val retryAfter: Duration) : Decision
    }

    /** Failures and running attempts of one key, and when its lock ends. */
    private open class Count(var failures: Int, var running: Int, var lockedUntil: Instant)

    private class Account(var lastFailure: Instant) : Count(0, 0, Instant.MIN)

    private class Source(val windowStart: Instant) : Count(0, 0, Instant.MIN)

    // One map for both kinds, so the bound covers everything kept. Keys of the two kinds never collide:
    // each digest starts from a different prefix.
    private val kept = Bounded()
    private var allWindowStart: Instant = Instant.MIN
    private val all = Count(0, 0, Instant.MIN)

    @Synchronized
    fun begin(email: String?, ip: String): Decision {
        val now = clock.instant()
        forgetExpired(now)
        val accountKey = accountKey(email, ip)
        val ipKey = ipKey(ip)
        val account = kept[accountKey] as Account?
        val source = kept[ipKey] as Source?
        val until = listOfNotNull(all.lockedUntil, source?.lockedUntil, account?.lockedUntil).max()
        if (until.isAfter(now)) {
            return Decision.Blocked(Duration.between(now, until))
        }
        if (full(all, ALL_LIMIT) || (source != null && full(source, IP_LIMIT)) ||
            (account != null && full(account, ACCOUNT_LIMIT))
        ) {
            return Decision.Blocked(RUNNING_WAIT)
        }
        all.running++
        (source ?: Source(now).also { kept[ipKey] = it }).running++
        (account ?: Account(now).also { kept[accountKey] = it }).running++
        return Decision.Allowed
    }

    @Synchronized
    fun failed(email: String?, ip: String) {
        val now = clock.instant()
        end(email, ip)
        countForAll(now)
        countForSource(ipKey(ip), now)
        countForAccount(accountKey(email, ip), now)
    }

    @Synchronized
    fun succeeded(email: String?, ip: String) {
        end(email, ip)
        val key = accountKey(email, ip)
        if ((kept[key] as Account?)?.running == 0) {
            kept.remove(key)
        }
    }

    /** The attempt ended without a verdict on the credentials, such as a failing account lookup. */
    @Synchronized
    fun released(email: String?, ip: String) {
        end(email, ip)
    }

    @Synchronized
    internal fun entries(): Int = kept.size

    /** No new attempt while the failures and the attempts still running already reach the limit. */
    private fun full(count: Count, limit: Int): Boolean = count.running > 0 && count.failures + count.running >= limit

    private fun end(email: String?, ip: String) {
        all.running = maxOf(0, all.running - 1)
        for (key in listOf(ipKey(ip), accountKey(email, ip))) {
            val count = kept[key] as Count? ?: continue
            count.running = maxOf(0, count.running - 1)
            if (count.running == 0 && count.failures == 0) {
                kept.remove(key)
            }
        }
    }

    private fun countForAll(now: Instant) {
        if (!now.isBefore(allWindowStart.plus(ALL_WINDOW))) {
            allWindowStart = now
            all.failures = 0
        }
        all.failures++
        if (all.failures >= ALL_LIMIT) {
            all.lockedUntil = now.plus(ALL_LOCK)
            all.failures = 0
            allWindowStart = now
            log.warn("Local login locked for all: {} failures within {}", ALL_LIMIT, ALL_WINDOW)
        }
    }

    private fun countForSource(key: String, now: Instant) {
        val source = kept[key] as Source? ?: Source(now).also { kept[key] = it }
        source.failures++
        if (source.failures >= IP_LIMIT && !source.lockedUntil.isAfter(now)) {
            source.lockedUntil = now.plus(IP_LOCK)
            log.warn("Local login locked for ip {}: {} failures within {}", key.take(LOG_KEY), IP_LIMIT, IP_WINDOW)
        }
    }

    private fun countForAccount(key: String, now: Instant) {
        val account = kept[key] as Account? ?: Account(now).also { kept[key] = it }
        account.failures++
        account.lastFailure = now
        if (account.failures >= ACCOUNT_LIMIT) {
            val doublings = minOf(account.failures - ACCOUNT_LIMIT, MAX_DOUBLINGS)
            val lock = minOf(ACCOUNT_FIRST_LOCK.multipliedBy(1L shl doublings), ACCOUNT_MAX_LOCK)
            account.lockedUntil = now.plus(lock)
            log.warn("Local login locked for email+ip {}: failure {}, {}", key.take(LOG_KEY), account.failures, lock)
        }
    }

    /**
     * Drops what has run out. An attempt still running on a dropped entry ends without finding it; its failure, if
     * any, starts a new entry, as it would after the hour or the window anyway.
     */
    private fun forgetExpired(now: Instant) {
        kept.values.removeIf {
            when (it) {
                is Account -> !now.isBefore(it.lastFailure.plus(ACCOUNT_KEEP))
                is Source -> !now.isBefore(maxOf(it.windowStart.plus(IP_WINDOW), it.lockedUntil))
                else -> true
            }
        }
    }

    /** Access order: past the bound the entry least recently started or counted goes first. */
    private inner class Bounded : LinkedHashMap<String, Any>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Any>): Boolean = size > maxEntries
    }

    companion object {
        const val MAX_ENTRIES = 10_000

        private const val ACCOUNT_LIMIT = 5
        private val ACCOUNT_FIRST_LOCK: Duration = Duration.ofMinutes(1)
        private val ACCOUNT_MAX_LOCK: Duration = Duration.ofMinutes(15)
        private const val MAX_DOUBLINGS = 4
        private val ACCOUNT_KEEP: Duration = Duration.ofHours(1)
        private const val IP_LIMIT = 10
        private val IP_WINDOW: Duration = Duration.ofMinutes(10)
        private val IP_LOCK: Duration = Duration.ofMinutes(10)
        private const val ALL_LIMIT = 120
        private val ALL_WINDOW: Duration = Duration.ofMinutes(1)
        private val ALL_LOCK: Duration = Duration.ofMinutes(1)

        // A refusal because other attempts are still running: they end within a bcrypt check.
        private val RUNNING_WAIT: Duration = Duration.ofSeconds(1)
        private const val LOG_KEY = 8

        private val log = LoggerFactory.getLogger(LocalLoginAttempts::class.java)

        private fun accountKey(email: String?, ip: String): String =
            digest("account\u0000" + (email ?: "").lowercase(Locale.ROOT) + "\u0000" + ip)

        private fun ipKey(ip: String): String = digest("ip\u0000$ip")

        private fun digest(value: String): String {
            val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(StandardCharsets.UTF_8))
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }
    }
}
