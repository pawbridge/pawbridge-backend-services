package com.pawbridge.backend.user.internal.shelter.application

import com.pawbridge.backend.common.error.BusinessException

class ShelterMembershipRejectedException(private val reason: Reason) :
    BusinessException(reason.status(), reason.code, reason.message()) {

    enum class Reason(
        private val status: Int,
        val code: String,
        private val message: String,
    ) {
        TOKEN_INVALID(401, "INVALID_TOKEN", "유효하지 않은 토큰입니다."),
        FORBIDDEN(403, "SHELTER_APPLICATION_FORBIDDEN", "보호소 신청을 처리할 권한이 없습니다."),
        NOT_FOUND(404, "SHELTER_APPLICATION_NOT_FOUND", "보호소 신청을 찾을 수 없습니다."),
        CONFLICT(409, "SHELTER_APPLICATION_CONFLICT", "이미 대기 중이거나 처리된 신청입니다. 상태를 다시 확인해주세요."),
        INVALID(400, "SHELTER_APPLICATION_INVALID", "신청 이름, 등록번호 또는 처리 사유를 확인해주세요."),
        INVALID_INPUT(400, "INVALID_REQUEST", "입력값이 올바르지 않습니다."),
        SHELTER_NOT_FOUND(400, "SHELTER_NOT_FOUND", "존재하지 않는 보호소 등록번호입니다."),
        SHELTER_UNAVAILABLE(503, "SHELTER_UNAVAILABLE", "보호소 정보를 확인할 수 없습니다. 잠시 후 다시 시도해주세요."),
        ;

        // Java callers use the record-style accessor names.
        fun status(): Int = status

        fun message(): String = message
    }

    fun reason(): Reason = reason
}
