package com.pawbridge.backend.community.internal.post.application

import com.pawbridge.backend.common.error.BusinessException

class InvalidPostSearchInputException(cause: Throwable? = null) :
    BusinessException(400, "INVALID_SEARCH_INPUT", "검색 입력을 확인해 주세요.", cause)
