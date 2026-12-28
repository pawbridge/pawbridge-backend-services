package com.pawbridge.backend.user.internal.login.web

import com.pawbridge.backend.user.internal.login.application.LocalLogin
import com.pawbridge.backend.user.internal.login.application.LocalLoginAttempts
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.authentication.AuthenticationManager
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

class LocalLoginFilterTest {
    @Test
    fun `인증 중에 인증 결과가 아닌 예외가 날 때__로그인을 거듭해도__진행 중인 시도로 남아 다음 로그인을 막지 않는다`() {
        // given
        val manager = mockk<AuthenticationManager>()
        every { manager.authenticate(any()) } throws IllegalStateException("synthetic unexpected failure")
        val attempts = LocalLoginAttempts(Clock.fixed(Instant.parse("2026-12-28T00:00:00Z"), ZoneId.of("Asia/Seoul")))
        val filter = LocalLoginFilter(manager, mockk<LocalLogin>(), attempts)

        // when
        repeat(6) {
            assertThrows(IllegalStateException::class.java) {
                filter.doFilter(request(), MockHttpServletResponse(), MockFilterChain())
            }
        }

        // then
        assertEquals(LocalLoginAttempts.Decision.Allowed, attempts.begin(EMAIL, IP))
    }

    private fun request(): MockHttpServletRequest {
        val request = MockHttpServletRequest("POST", LocalLoginFilter.PATH)
        request.servletPath = LocalLoginFilter.PATH
        request.contentType = "application/json"
        request.setContent("{\"email\":\"$EMAIL\",\"password\":\"synthetic-password\"}".toByteArray())
        request.addHeader("CF-Connecting-IP", IP)
        return request
    }

    private companion object {
        private const val EMAIL = "admin@example.invalid"
        private const val IP = "203.0.113.7"
    }
}
