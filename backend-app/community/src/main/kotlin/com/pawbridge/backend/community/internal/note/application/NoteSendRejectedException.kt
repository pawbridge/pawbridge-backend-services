package com.pawbridge.backend.community.internal.note.application

import com.pawbridge.backend.common.error.BusinessException

class NoteSendRejectedException(private val reason: Reason) :
    BusinessException(reason.status, reason.code, reason.message) {

    enum class Reason(val status: Int, val code: String, val message: String) {
        LOGIN(401, "LOGIN_REQUIRED", "로그인이 필요합니다."),
        INVALID_REQUEST(400, "INVALID_REQUEST", "받는 사람과 쪽지 내용을 확인해 주세요."),
        INVALID_BODY(400, "INVALID_REQUEST", "쪽지는 1~5,000자로 작성해 주세요."),
        INVALID_CONTEXT(400, "INVALID_REQUEST", "연락할 글을 확인해 주세요."),
        INACTIVE(403, "MEMBER_INACTIVE", "이용할 수 없는 회원입니다."),
        GONE(410, "NOTE_SEND_EXPIRED", "이 전송은 이미 처리되었으며 더 이상 보관되어 있지 않습니다."),
        CONFLICT(409, "NOTE_SEND_CONFLICT", "같은 전송 키로 다른 내용을 보낼 수 없습니다."),
        BLOCKED(403, "NOTE_BLOCKED", "차단된 상대에게 쪽지를 보낼 수 없습니다."),
        RATE_LIMIT(429, "NOTE_RATE_LIMITED", "쪽지 발송 한도에 도달했습니다. 잠시 후 다시 이용해 주세요."),
        NOT_FOUND(404, "NOTE_NOT_FOUND", "쪽지를 찾을 수 없습니다."),
        REPLY_MISMATCH(400, "INVALID_REQUEST", "답장할 쪽지와 받는 사람이 일치하지 않습니다."),
        CONTEXT_AUTHOR(400, "INVALID_REQUEST", "연락할 글의 작성자를 확인해 주세요."),
    }

    fun reason(): Reason = reason
}
