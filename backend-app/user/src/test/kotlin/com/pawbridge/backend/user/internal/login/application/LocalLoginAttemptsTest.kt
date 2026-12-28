package com.pawbridge.backend.user.internal.login.application

import com.pawbridge.backend.user.internal.login.application.LocalLoginAttempts.Decision
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

class LocalLoginAttemptsTest {
    private val clock = MovingClock()
    private val attempts = LocalLoginAttempts(clock)

    @Test
    fun `같은 이메일과 IP로 틀릴 때__5번째 실패 뒤에__1분 동안 막고 지나면 다시 받는다`() {
        // given
        repeat(4) { fail(EMAIL, IP) }
        assertEquals(Decision.Allowed, attempts.begin(EMAIL, IP))

        // when
        attempts.failed(EMAIL, IP)

        // then
        assertEquals(Decision.Blocked(Duration.ofMinutes(1)), attempts.begin(EMAIL, IP))
        clock.advance(Duration.ofSeconds(59))
        assertEquals(Decision.Blocked(Duration.ofSeconds(1)), attempts.begin(EMAIL, IP))
        clock.advance(Duration.ofSeconds(1))
        assertEquals(Decision.Allowed, attempts.begin(EMAIL, IP))
    }

    @Test
    fun `잠금이 풀린 뒤에도 계속 틀릴 때__실패마다__대기가 두 배로 늘고 15분에서 멈춘다`() {
        // given
        repeat(5) { fail(EMAIL, IP) }
        val waits = mutableListOf<Duration>()

        // when
        repeat(5) {
            val blocked = attempts.begin(EMAIL, IP) as Decision.Blocked
            waits += blocked.retryAfter
            clock.advance(blocked.retryAfter)
            fail(EMAIL, IP)
        }

        // then
        assertEquals(listOf(1L, 2L, 4L, 8L, 15L).map(Duration::ofMinutes), waits)
        assertEquals(Decision.Blocked(Duration.ofMinutes(15)), attempts.begin(EMAIL, IP))
    }

    @Test
    fun `로그인에 성공했을 때__같은 이메일과 IP의 실패 기록을__지워 다시 5번을 받는다`() {
        // given
        repeat(4) { fail(EMAIL, IP) }
        assertEquals(Decision.Allowed, attempts.begin(EMAIL, IP))

        // when
        attempts.succeeded(EMAIL, IP)

        // then
        repeat(4) { fail(EMAIL, IP) }
        assertEquals(Decision.Allowed, attempts.begin(EMAIL, IP))
    }

    @Test
    fun `이메일 대소문자만 다를 때__실패를__같은 계정으로 센다`() {
        // given
        repeat(4) { fail("Admin@Example.invalid", IP) }

        // when
        fail("admin@example.invalid", IP)

        // then
        assertEquals(Decision.Blocked(Duration.ofMinutes(1)), attempts.begin("ADMIN@EXAMPLE.INVALID", IP))
    }

    @Test
    fun `다른 IP에서 같은 이메일을 틀렸을 때__새 IP의 로그인은__막지 않는다`() {
        // given
        repeat(5) { fail(EMAIL, IP) }

        // when
        val other = attempts.begin(EMAIL, OTHER_IP)

        // then
        assertEquals(Decision.Allowed, other)
    }

    @Test
    fun `마지막 실패 뒤 1시간이 지났을 때__이메일과 IP의 실패 수는__처음부터 다시 센다`() {
        // given
        repeat(4) { fail(EMAIL, IP) }
        clock.advance(Duration.ofHours(1))

        // when
        repeat(4) { fail(EMAIL, IP) }

        // then
        assertEquals(Decision.Allowed, attempts.begin(EMAIL, IP))
    }

    @Test
    fun `한 IP가 10분 안에 서로 다른 이메일로 10번 틀렸을 때__그 IP는__어느 이메일이든 10분 막는다`() {
        // given
        repeat(9) { fail("user$it@example.invalid", IP) }

        // when
        fail("user9@example.invalid", IP)

        // then
        assertEquals(Decision.Blocked(Duration.ofMinutes(10)), attempts.begin("new@example.invalid", IP))
        assertEquals(Decision.Allowed, attempts.begin("new@example.invalid", OTHER_IP))
        clock.advance(Duration.ofMinutes(10))
        assertEquals(Decision.Allowed, attempts.begin("new@example.invalid", IP))
    }

    @Test
    fun `한 IP의 실패가 10분 창을 넘겨 흩어졌을 때__IP 한도는__창마다 새로 센다`() {
        // given
        repeat(9) { fail("user$it@example.invalid", IP) }
        clock.advance(Duration.ofMinutes(10))

        // when
        fail("user9@example.invalid", IP)

        // then
        assertEquals(Decision.Allowed, attempts.begin("new@example.invalid", IP))
    }

    @Test
    fun `여러 IP에서 1분 안에 모두 120번 틀렸을 때__모든 로그인을__1분 동안 막는다`() {
        // given
        repeat(119) { fail("user$it@example.invalid", "10.0.${it / 200}.${it % 200}") }

        // when
        fail("user119@example.invalid", "10.9.9.9")

        // then
        assertEquals(Decision.Blocked(Duration.ofMinutes(1)), attempts.begin(EMAIL, IP))
        clock.advance(Duration.ofMinutes(1))
        assertEquals(Decision.Allowed, attempts.begin(EMAIL, IP))
    }

    @Test
    fun `전체 잠금이 풀렸을 때__동시에 오는 로그인을__다시 한도까지 받는다`() {
        // given
        repeat(120) { fail("user$it@example.invalid", "10.0.${it / 200}.${it % 200}") }
        clock.advance(Duration.ofMinutes(1))

        // when
        val started = (0 until 3).count { attempts.begin("next$it@example.invalid", "192.0.2.$it") == Decision.Allowed }

        // then
        assertEquals(3, started)
    }

    @Test
    fun `전체 실패가 한도 아래로 남은 채 1분이 지났을 때__실패 없이 동시에 오는 로그인을__모두 받는다`() {
        // given
        repeat(119) { fail("user$it@example.invalid", "10.0.${it / 200}.${it % 200}") }
        clock.advance(Duration.ofMinutes(1))

        // when
        val started = (0 until 3).count { attempts.begin("next$it@example.invalid", "192.0.2.$it") == Decision.Allowed }

        // then
        assertEquals(3, started)
    }

    @Test
    fun `IP 창이 끝난 직후일 때__표 정리 주기를 기다리지 않고__지난 창의 실패를 세지 않는다`() {
        // given
        repeat(9) { fail("user$it@example.invalid", IP) }
        clock.advance(Duration.ofMinutes(10).minusMillis(500))
        assertEquals(Decision.Allowed, attempts.begin("other@example.invalid", OTHER_IP))
        attempts.released("other@example.invalid", OTHER_IP)
        clock.advance(Duration.ofMillis(700))

        // when
        val started = (0 until 2).count { attempts.begin("new$it@example.invalid", IP) == Decision.Allowed }

        // then
        assertEquals(2, started)
    }

    @Test
    fun `IPv6 주소만 바꿔 가며 틀릴 때__같은 64비트 대역은__한 IP로 센다`() {
        // given
        repeat(9) { fail("user$it@example.invalid", "2001:db8:1:2::${it + 1}") }

        // when
        fail("user9@example.invalid", "2001:db8:1:2:ffff:ffff:ffff:ffff")

        // then
        assertEquals(Decision.Blocked(Duration.ofMinutes(10)), attempts.begin("new@example.invalid", "2001:0db8:0001:0002::abcd"))
        assertEquals(Decision.Allowed, attempts.begin("new@example.invalid", "2001:db8:1:3::1"))
    }

    @Test
    fun `전체 실패가 1분 창을 넘겨 흩어졌을 때__전체 한도는__창마다 새로 센다`() {
        // given
        repeat(119) { fail("user$it@example.invalid", "10.0.${it / 200}.${it % 200}") }
        clock.advance(Duration.ofMinutes(1))

        // when
        fail("user119@example.invalid", "10.9.9.9")

        // then
        assertEquals(Decision.Allowed, attempts.begin(EMAIL, IP))
    }

    @Test
    fun `시도가 결과 없이 동시에 몰려올 때__끝나지 않은 시도까지 합쳐__한도만큼만 비밀번호 확인을 허용한다`() {
        // given
        val sameEmail = LocalLoginAttempts(clock)
        val sameIp = LocalLoginAttempts(clock)
        val everywhere = LocalLoginAttempts(clock)

        // when
        val emailStarted = (0 until 200).count { sameEmail.begin(EMAIL, IP) == Decision.Allowed }
        val ipStarted = (0 until 200).count { sameIp.begin("user$it@example.invalid", IP) == Decision.Allowed }
        val allStarted = (0 until 200).count {
            everywhere.begin("user$it@example.invalid", "10.0.${it / 200}.${it % 200}") == Decision.Allowed
        }

        // then
        assertEquals(listOf(5, 10, 120), listOf(emailStarted, ipStarted, allStarted))
    }

    @Test
    fun `잠금이 풀린 뒤 동시에 몰려올 때__한도를 넘긴 이메일과 IP는__한 번에 하나만 확인한다`() {
        // given
        repeat(5) { fail(EMAIL, IP) }
        clock.advance(Duration.ofMinutes(1))

        // when
        val started = (0 until 50).count { attempts.begin(EMAIL, IP) == Decision.Allowed }

        // then
        assertEquals(1, started)
    }

    @Test
    fun `성공하거나 결과 없이 끝났을 때__진행 중으로 센 시도는__기억하는 항목에 남기지 않는다`() {
        // given
        repeat(100) { assertEquals(Decision.Allowed, attempts.begin("user$it@example.invalid", "10.0.${it / 200}.${it % 200}")) }

        // when
        repeat(50) { attempts.succeeded("user$it@example.invalid", "10.0.${it / 200}.${it % 200}") }
        (50 until 100).forEach { attempts.released("user$it@example.invalid", "10.0.${it / 200}.${it % 200}") }

        // then
        assertEquals(0, attempts.entries())
        assertEquals(listOf(Decision.Allowed), List(1) { attempts.begin(EMAIL, IP) })
    }

    @Test
    fun `막힌 시도일 때__시작하지 못한 요청은__기억하는 항목을 만들지 않는다`() {
        // given
        repeat(120) { fail("user$it@example.invalid", "10.0.${it / 200}.${it % 200}") }
        val before = attempts.entries()

        // when
        repeat(1_000) { attempts.begin("late$it@example.invalid", "192.0.${it / 200}.${it % 200}") }

        // then
        assertEquals(before, attempts.entries())
    }

    @Test
    fun `매번 다른 이메일과 IP로 3시간 몰아칠 때__기억하는 항목은__1분 120번에 유지 시간을 곱한 수를 넘지 않는다`() {
        // given
        var sent = 0
        var peak = 0

        // when
        repeat(3 * 60 * 6) {
            repeat(30) {
                val email = "attacker$sent@example.invalid"
                val ip = "198.51.${sent / 250 % 250}.${sent % 250}"
                sent++
                if (attempts.begin(email, ip) == Decision.Allowed) {
                    attempts.failed(email, ip)
                }
            }
            peak = maxOf(peak, attempts.entries())
            clock.advance(Duration.ofSeconds(10))
        }

        // then
        // The global limit lets at most 120 failures through per minute; each leaves an email+IP entry for an hour
        // and an IP entry for ten minutes. The lower check keeps the run from passing by remembering nothing.
        assertTrue(peak > 120 * 30, "the run must keep about an hour of failures: $peak")
        assertTrue(peak <= 120 * 60 + 120 * 10, "entries $peak exceed the bound")
    }

    @Test
    fun `기억할 항목이 상한을 넘을 때__가장 오래 쓰지 않은 항목부터__지워 상한을 지킨다`() {
        // given
        val small = LocalLoginAttempts(clock, maxEmailIpCounts = 2, maxIpCounts = 2)
        fun failOn(email: String) {
            assertEquals(Decision.Allowed, small.begin(email, IP))
            small.failed(email, IP)
        }
        repeat(4) { failOn("a@example.invalid") }
        failOn("b@example.invalid")
        small.begin("a@example.invalid", IP)
        small.released("a@example.invalid", IP)

        // when
        failOn("c@example.invalid")

        // then
        assertEquals(3, small.entries())
        failOn("a@example.invalid")
        assertEquals(Decision.Blocked(Duration.ofMinutes(1)), small.begin("a@example.invalid", IP))
    }

    private fun fail(email: String, ip: String) {
        assertEquals(Decision.Allowed, attempts.begin(email, ip), "the failure must start as an allowed attempt")
        attempts.failed(email, ip)
    }

    private class MovingClock : Clock() {
        private var now: Instant = Instant.parse("2026-12-28T00:00:00Z")

        fun advance(by: Duration) {
            now = now.plus(by)
        }

        override fun instant(): Instant = now

        override fun getZone(): ZoneId = ZoneId.of("Asia/Seoul")

        override fun withZone(zone: ZoneId): Clock = this
    }

    private companion object {
        private const val EMAIL = "admin@example.invalid"
        private const val IP = "203.0.113.7"
        private const val OTHER_IP = "198.51.100.9"
    }
}
