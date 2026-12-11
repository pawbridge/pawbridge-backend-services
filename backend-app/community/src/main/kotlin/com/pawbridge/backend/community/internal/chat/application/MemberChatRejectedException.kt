package com.pawbridge.backend.community.internal.chat.application

import com.pawbridge.backend.common.error.BusinessException

/** 채팅 요청을 받아들이지 못한 사유. HTTP 응답과 소켓 실패 프레임이 같은 상태와 문구를 쓴다. */
class MemberChatRejectedException(
    status: Int,
    errorCode: String,
    message: String,
) : BusinessException(status, errorCode, message)
