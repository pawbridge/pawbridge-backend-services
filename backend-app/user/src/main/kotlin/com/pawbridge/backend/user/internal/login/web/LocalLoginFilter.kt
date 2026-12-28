package com.pawbridge.backend.user.internal.login.web

import com.fasterxml.jackson.databind.ObjectMapper
import com.pawbridge.backend.user.internal.login.application.LocalLogin
import com.pawbridge.backend.user.internal.login.application.LocalLoginAttempts
import com.pawbridge.backend.user.internal.session.web.RefreshCookies
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import org.springframework.http.HttpHeaders
import org.springframework.security.authentication.AuthenticationManager
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.authentication.InternalAuthenticationServiceException
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.security.core.GrantedAuthority
import org.springframework.security.core.AuthenticationException
import org.springframework.security.core.userdetails.UsernameNotFoundException
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter
import java.io.IOException
import java.time.Duration

/** The original JSON authentication filter; no MVC validation or additional method policy. */
class LocalLoginFilter(
    manager: AuthenticationManager,
    private val login: LocalLogin,
    private val attempts: LocalLoginAttempts,
) : UsernamePasswordAuthenticationFilter() {

    init {
        setAuthenticationManager(manager)
        setFilterProcessesUrl(PATH)
    }

    override fun attemptAuthentication(request: HttpServletRequest, response: HttpServletResponse): Authentication? {
        val input = read(request)
        val attempt = Attempt(input.email, clientIp(request))

        // Refused before the password check: a bcrypt check costs about 50 ms of CPU.
        val decision = attempts.begin(attempt.email, attempt.ip)
        if (decision is LocalLoginAttempts.Decision.Blocked) {
            tooMany(response, decision.retryAfter)
            return null
        }
        request.setAttribute(ATTEMPT, attempt)

        try {
            return getAuthenticationManager().authenticate(
                UsernamePasswordAuthenticationToken(input.email, input.password, ArrayList<GrantedAuthority>()),
            )
        } catch (failure: InternalAuthenticationServiceException) {
            throw InternalAuthenticationServiceException("Local login authentication failed")
        } catch (failure: Throwable) {
            // An AuthenticationException ends the attempt in unsuccessfulAuthentication. Nothing else would.
            if (failure !is AuthenticationException) {
                attempts.released(attempt.email, attempt.ip)
            }
            throw failure
        }
    }

    override fun successfulAuthentication(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
        authentication: Authentication,
    ) {
        val account = (authentication.principal as LocalLoginPrincipal).account
        (request.getAttribute(ATTEMPT) as Attempt?)?.let { attempts.succeeded(it.email, it.ip) }
        val completed: LocalLogin.CompletedLogin
        try {
            completed = login.complete(account)
        } catch (failure: RuntimeException) {
            throw IllegalStateException("Local login completion failed: " + failure.javaClass.name)
        }
        response.addHeader(HttpHeaders.SET_COOKIE, RefreshCookies.issue(completed.refreshToken!!).toString())
        val body = LoginResponse(
            account.userId,
            account.email,
            account.name,
            account.role,
            account.careRegNo,
            completed.accessToken,
        )
        write(response, 200, "로그인에 성공했습니다.", body)
    }

    override fun unsuccessfulAuthentication(
        request: HttpServletRequest,
        response: HttpServletResponse,
        failure: AuthenticationException,
    ) {
        (request.getAttribute(ATTEMPT) as Attempt?)?.let { attempt ->
            // Only a wrong email or password counts; a failing account lookup is not the caller's guess.
            val wrongCredentials = failure is BadCredentialsException || failure is UsernameNotFoundException
            if (wrongCredentials) attempts.failed(attempt.email, attempt.ip) else attempts.released(attempt.email, attempt.ip)
        }
        val message = when (failure) {
            is BadCredentialsException -> "이메일 또는 비밀번호가 일치하지 않습니다."
            is UsernameNotFoundException -> "존재하지 않는 사용자입니다."
            else -> "인증에 실패했습니다."
        }
        write(response, 401, message, null)
    }

    private data class Attempt(val email: String?, val ip: String)

    private fun read(request: HttpServletRequest): LoginRequest {
        try {
            return ObjectMapper().readValue(request.inputStream, LoginRequest::class.java)
        } catch (failure: IOException) {
            throw RuntimeException("로그인 요청 처리 중 오류가 발생했습니다.")
        }
    }

    @JvmRecord
    data class LoginRequest(
        @field:Email @field:NotBlank val email: String?,
        @field:NotBlank val password: String?,
    ) {
        override fun toString(): String {
            return "LocalLoginRequest"
        }
    }

    /** The refresh token is deliberately absent: it travels only in the HttpOnly refresh cookie. */
    @JvmRecord
    private data class LoginResponse(
        val userId: Long,
        val email: String?,
        val name: String?,
        val role: String?,
        val careRegNo: String?,
        val accessToken: String?,
    )

    @JvmRecord
    private data class Envelope(
        val code: Int,
        val message: String?,
        val data: Any?,
    )

    companion object {
        const val PATH = "/api/v1/auth/login"
        private val ATTEMPT = LocalLoginFilter::class.java.name + ".attempt"

        /**
         * Every public request reaches the server through Cloudflare, which sets CF-Connecting-IP to the address it
         * received and replaces any value the client sent. Without it the request came from inside, so the socket
         * address is the caller.
         */
        private fun clientIp(request: HttpServletRequest): String {
            val cloudflare = request.getHeader("CF-Connecting-IP")?.trim()
            return if (cloudflare.isNullOrEmpty()) request.remoteAddr ?: "unknown" else cloudflare
        }

        private fun tooMany(response: HttpServletResponse, retryAfter: Duration) {
            val seconds = maxOf(1L, (retryAfter.toMillis() + 999) / 1000)
            val wait = if (seconds < 60) "${seconds}초" else "${(seconds + 59) / 60}분"
            response.setHeader(HttpHeaders.RETRY_AFTER, seconds.toString())
            write(response, 429, "로그인 시도가 너무 많습니다. $wait 뒤 다시 시도해 주세요.", null)
        }

        private fun write(response: HttpServletResponse, code: Int, message: String, data: Any?) {
            response.status = code
            response.contentType = "application/json"
            response.characterEncoding = "UTF-8"
            response.writer.write(ObjectMapper().writeValueAsString(Envelope(code, message, data)))
        }
    }
}
