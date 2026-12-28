package com.pawbridge.backend.user.internal.login.web

import com.pawbridge.backend.user.internal.login.application.LocalLogin
import com.pawbridge.backend.user.internal.login.application.LocalLoginAttempts
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.authentication.AuthenticationManager
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

class LocalLoginFilterTest {
    private val attempts = LocalLoginAttempts(Clock.fixed(Instant.parse("2026-12-28T00:00:00Z"), ZoneId.of("Asia/Seoul")))

    @ParameterizedTest
    @ValueSource(strings = ["RuntimeException", "Error"])
    fun `인증 중에 인증 결과가 아닌 예외가 날 때__로그인을 거듭해도__진행 중으로 남지 않아 다음 로그인을 막지 않는다`(kind: String) {
        // given
        val manager = mockk<AuthenticationManager>()
        val thrown = if (kind == "Error") SyntheticError() else IllegalStateException("synthetic unexpected failure")
        every { manager.authenticate(any()) } throws thrown
        val filter = LocalLoginFilter(manager, mockk<LocalLogin>(), attempts)

        // when
        repeat(6) {
            assertThrows(thrown.javaClass) { filter.doFilter(request(), MockHttpServletResponse(), MockFilterChain()) }
        }

        // then
        assertEquals(LocalLoginAttempts.Decision.Allowed, attempts.begin(EMAIL, IP))
    }

    @Test
    fun `같은 이메일과 IP의 시도가 아직 진행 중일 때__더 로그인하면__비밀번호를 확인하지 않고 초 단위로 안내한다`() {
        // given
        repeat(5) { attempts.begin(EMAIL, IP) }
        val filter = LocalLoginFilter(mockk<AuthenticationManager>(), mockk<LocalLogin>(), attempts)
        val response = MockHttpServletResponse()

        // when
        filter.doFilter(request(), response, MockFilterChain())

        // then
        assertEquals(429, response.status)
        assertEquals("1", response.getHeader("Retry-After"))
        assertTrue(response.contentAsString.contains("로그인 시도가 너무 많습니다. 1초 뒤 다시 시도해 주세요."), response.contentAsString)
    }

    private class SyntheticError : Error("synthetic unexpected error")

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
