package com.pawbridge.backend.community.internal.note.application

import com.pawbridge.backend.common.error.BusinessException

class PrivateNoteListRejectedException(private val reason: Reason) :
    BusinessException(reason.status, reason.code, reason.message) {

    enum class Reason(val status: Int, val code: String, val message: String) {
        INVALID_PAGE(400, "INVALID_REQUEST", "페이지 범위를 확인해 주세요."),
        INVALID_BOX(400, "INVALID_REQUEST", "쪽지함을 확인해 주세요."),
        LOGIN(401, "LOGIN_REQUIRED", "로그인이 필요합니다."),
        INACTIVE(403, "MEMBER_INACTIVE", "이용할 수 없는 회원입니다."),
    }

    fun reason(): Reason = reason
}
