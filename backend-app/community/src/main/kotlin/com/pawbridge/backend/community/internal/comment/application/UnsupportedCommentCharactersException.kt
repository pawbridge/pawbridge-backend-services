package com.pawbridge.backend.community.internal.comment.application

import com.pawbridge.backend.common.error.BusinessException

class UnsupportedCommentCharactersException(cause: Throwable?) :
    BusinessException(400, "UNSUPPORTED_CHARACTERS", "일부 이모지 등 지원하지 않는 문자를 제외해 주세요.", cause)
