package com.pawbridge.backend.community.internal.note.application

import com.pawbridge.backend.common.error.BusinessException

class NoteReadMutationRejectedException(private val reason: Reason) :
    BusinessException(reason.status, reason.code, reason.message) {

    enum class Reason(val status: Int, val code: String, val message: String) {
        LOGIN(401, "LOGIN_REQUIRED", "로그인이 필요합니다."),
        INACTIVE(403, "MEMBER_INACTIVE", "이용할 수 없는 회원입니다."),
        NOT_FOUND(404, "NOTE_NOT_FOUND", "쪽지를 찾을 수 없습니다."),
    }

    fun reason(): Reason = reason
}
