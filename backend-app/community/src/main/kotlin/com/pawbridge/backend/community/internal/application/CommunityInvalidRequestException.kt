package com.pawbridge.backend.community.internal.application

import com.pawbridge.backend.common.error.BusinessException

/** community 요청 값이 업무 규칙에 맞지 않을 때(예: 열람할 수 없는 열로 정렬). */
class CommunityInvalidRequestException(message: String) : BusinessException(400, "INVALID_REQUEST", message)
