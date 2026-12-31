package com.pawbridge.backend.community.internal.usage.web

import com.pawbridge.backend.community.internal.usage.application.UsageClient
import com.pawbridge.backend.community.internal.usage.application.UsageDevice
import com.pawbridge.backend.community.internal.usage.application.UsageItem
import com.pawbridge.backend.community.internal.usage.application.UsageRecorder
import com.pawbridge.backend.community.internal.usage.application.UsageTraffic
import com.pawbridge.backend.community.internal.visit.application.KnownBots
import com.pawbridge.backend.community.internal.visit.application.VisitIdentity
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.CacheControl
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseCookie
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import java.time.Duration

/**
 * 화면이 보내는 이용 기록을 받는다. 방문자 쿠키가 화면과 같은 주소(www)에 남도록, 브라우저는 www로 보내고
 * 화면 서버(Worker)가 이 주소로 넘긴다. 회원 토큰은 읽지 않는다.
 */
@RestController
class UsageRecordController(private val recorder: UsageRecorder, origins: String) {
    data class Batch(val automation: Boolean? = null, val items: List<UsageItem>? = null)

    private val origins: Set<String> = origins.split(",").map(String::trim).filter(String::isNotEmpty).toSet()

    @PostMapping("/api/v1/usage-records")
    fun record(request: HttpServletRequest, @RequestBody batch: Batch): ResponseEntity<Void> {
        checkOrigin(request)
        if (cookie(request, OFF_COOKIE) == null) {
            val userAgent = request.getHeader(HttpHeaders.USER_AGENT)
            val traffic = when {
                KnownBots.matches(userAgent) -> UsageTraffic.BOT
                batch.automation == true -> UsageTraffic.AUTOMATION
                else -> UsageTraffic.NORMAL
            }
            recorder.record(
                cookie(request, VisitIdentity.NAME),
                UsageClient(traffic, UsageDevice.fromUserAgent(userAgent)),
                batch.items.orEmpty().take(MAX_ITEMS),
            )
        }
        return noContent().build()
    }

    /** 기록을 먼저 지운다. 지우지 못하면 오류로 답하고 쿠키를 그대로 둬서 다시 시도할 수 있게 한다. */
    @PostMapping("/api/v1/usage-records/opt-out")
    fun optOut(request: HttpServletRequest): ResponseEntity<Void> {
        checkOrigin(request)
        recorder.forget(cookie(request, VisitIdentity.NAME))
        return noContent()
            .header(HttpHeaders.SET_COOKIE, setCookie(VisitIdentity.NAME, "", Duration.ZERO, httpOnly = true))
            .header(HttpHeaders.SET_COOKIE, setCookie(OFF_COOKIE, "1", OFF_LIFETIME, httpOnly = false))
            .build()
    }

    @PostMapping("/api/v1/usage-records/opt-in")
    fun optIn(request: HttpServletRequest): ResponseEntity<Void> {
        checkOrigin(request)
        return noContent().header(HttpHeaders.SET_COOKIE, setCookie(OFF_COOKIE, "", Duration.ZERO, httpOnly = false)).build()
    }

    private fun noContent(): ResponseEntity.BodyBuilder =
        ResponseEntity.status(HttpStatus.NO_CONTENT).cacheControl(CacheControl.noStore())

    private fun checkOrigin(request: HttpServletRequest) {
        if (request.getHeader(HttpHeaders.ORIGIN) !in origins) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "허용된 출처의 요청만 가능합니다.")
        }
    }

    private fun cookie(request: HttpServletRequest, name: String): String? =
        request.cookies?.filter { it.name == name }?.singleOrNull()?.value

    private fun setCookie(name: String, value: String, maxAge: Duration, httpOnly: Boolean): String =
        ResponseCookie.from(name, value).secure(true).httpOnly(httpOnly).sameSite("Lax").path("/").maxAge(maxAge).build().toString()

    companion object {
        /** 끔 표시. 방문자 번호가 없는 값이고, 화면이 읽어 보내기를 멈추므로 HttpOnly가 아니다. */
        const val OFF_COOKIE: String = "__Host-pb_usage_off"
        private const val MAX_ITEMS = 50

        /** 브라우저가 허용하는 가장 긴 기간(400일). 끈 사람에게 되도록 다시 묻지 않는다. */
        private val OFF_LIFETIME = Duration.ofDays(400)
    }
}
