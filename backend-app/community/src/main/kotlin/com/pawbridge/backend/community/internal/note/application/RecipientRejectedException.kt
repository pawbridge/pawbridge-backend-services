package com.pawbridge.backend.community.internal.note.application

import com.pawbridge.backend.common.error.BusinessException

class RecipientRejectedException(private val reason: Reason) :
    BusinessException(reason.status, reason.code, reason.message) {

    enum class Reason(val status: Int, val code: String, val message: String) {
        LOGIN(401, "LOGIN_REQUIRED", "로그인이 필요합니다."),
        INACTIVE(403, "MEMBER_INACTIVE", "이용할 수 없는 회원입니다."),
        // 차단 관계뿐 아니라 자기 자신에게 보내려는 경우도 이 사유로 거절한다.
        BLOCKED(403, "NOTE_RECIPIENT_NOT_ALLOWED", "이 상대에게 쪽지를 보낼 수 없습니다."),
    }

    fun reason(): Reason = reason
}
