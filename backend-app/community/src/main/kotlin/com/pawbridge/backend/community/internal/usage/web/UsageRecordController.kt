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
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException

/**
 * 화면이 보내는 이용 기록을 받는다. 방문자 쿠키가 화면과 같은 주소(www)에 남도록, 브라우저는 www로 보내고
 * 화면 서버(Worker)가 이 주소로 넘긴다. 로그인 토큰이 유효하면 회원 번호도 받고,
 * 없거나 틀리면 비로그인으로 받는다(OptionalBearerAuthenticationFilter).
 */
@RestController
class UsageRecordController(private val recorder: UsageRecorder, origins: String) {
    data class Batch(val automation: Boolean? = null, val items: List<UsageItem?>? = null)

    private val origins: Set<String> = origins.split(",").map(String::trim).filter(String::isNotEmpty).toSet()

    @PostMapping("/api/v1/usage-records")
    fun record(
        request: HttpServletRequest,
        @RequestBody batch: Batch,
        @AuthenticationPrincipal memberId: Long?,
    ): ResponseEntity<Void> {
        checkOrigin(request)
        val userAgent = request.getHeader(HttpHeaders.USER_AGENT)
        val traffic = when {
            KnownBots.matches(userAgent) -> UsageTraffic.BOT
            batch.automation == true -> UsageTraffic.AUTOMATION
            else -> UsageTraffic.NORMAL
        }
        recorder.record(
            request.cookies?.filter { it.name == VisitIdentity.NAME }?.singleOrNull()?.value,
            UsageClient(traffic, UsageDevice.fromUserAgent(userAgent), memberId),
            batch.items.orEmpty().filterNotNull().take(MAX_ITEMS),
        )
        return ResponseEntity.status(HttpStatus.NO_CONTENT).cacheControl(CacheControl.noStore()).build()
    }

    private fun checkOrigin(request: HttpServletRequest) {
        if (request.getHeader(HttpHeaders.ORIGIN) !in origins) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "허용된 출처의 요청만 가능합니다.")
        }
    }

    private companion object {
        private const val MAX_ITEMS = 50
    }
}
