package com.pawbridge.backend.user.internal.session.web

import com.pawbridge.backend.common.error.ErrorResponse
import com.pawbridge.backend.user.internal.session.application.AuthSessionRejectedException
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice

/**
 * 세션 거절에만 응답하는 어드바이스. 거절할 때 리프레시 쿠키를 지워야 하는데, 공통 어드바이스는 응답 헤더를
 * 모르기 때문에 남겨 둔다. 그 밖의 오류는 공통 어드바이스가 쿠키를 그대로 둔 채 응답한다(세션이 아직 유효할 수 있어
 * 다시 시도할 수 있게).
 *
 * 공통 어드바이스보다 먼저 확인되도록 순서를 한 칸 앞에 둔다.
 */
@Order(Ordered.LOWEST_PRECEDENCE - 1)
@RestControllerAdvice(assignableTypes = [AuthSessionController::class])
class AuthSessionExceptionHandler {

    @ExceptionHandler(AuthSessionRejectedException::class)
    fun rejected(failure: AuthSessionRejectedException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(failure.status)
            .header(HttpHeaders.SET_COOKIE, RefreshCookies.clear().toString())
            .body(ErrorResponse(failure.status, failure.errorCode, failure.message))
}
