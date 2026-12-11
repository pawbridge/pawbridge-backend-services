package com.pawbridge.backend.community.internal.note.application

import com.pawbridge.backend.common.error.BusinessException

class BlockStatusRejectedException(private val reason: Reason) :
    BusinessException(reason.status, reason.code, reason.message) {

    enum class Reason(val status: Int, val code: String, val message: String) {
        INVALID_MEMBERS(400, "INVALID_REQUEST", "작성자 식별자는 1~100개의 양수여야 합니다."),
        LOGIN(401, "LOGIN_REQUIRED", "로그인이 필요합니다."),
        INACTIVE(403, "MEMBER_INACTIVE", "이용할 수 없는 회원입니다."),
    }

    fun reason(): Reason = reason
}
