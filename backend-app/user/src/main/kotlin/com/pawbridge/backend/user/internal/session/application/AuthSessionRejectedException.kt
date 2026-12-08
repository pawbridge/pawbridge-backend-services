package com.pawbridge.backend.user.internal.session.application

import com.pawbridge.backend.common.error.BusinessException

/**
 * 리프레시 토큰으로 세션을 이어 가지 못한 경우. 응답에서 브라우저 쿠키를 지워야 해서 session 웹 계층의
 * 어드바이스가 직접 응답한다.
 */
class AuthSessionRejectedException(private val reason: Reason?) :
    BusinessException(401, code(reason), message(reason)) {

    enum class Reason {
        /** No refresh cookie was sent. */
        MISSING,

        /** Unknown, expired or revoked token. */
        INVALID,

        /** A token that was already rotated away was presented again; its session has been revoked. */
        REUSED,
    }

    fun reason(): Reason? = reason

    private companion object {
        // Reuse gets the same code and message as an invalid token so the response does not confirm a stolen token.
        private fun code(reason: Reason?): String = if (reason == Reason.MISSING) "REFRESH_TOKEN_MISSING" else "INVALID_TOKEN"

        private fun message(reason: Reason?): String {
            if (reason == Reason.MISSING) {
                return "리프레시 토큰을 찾을 수 없습니다."
            }
            return "유효하지 않은 토큰입니다."
        }
    }
}
