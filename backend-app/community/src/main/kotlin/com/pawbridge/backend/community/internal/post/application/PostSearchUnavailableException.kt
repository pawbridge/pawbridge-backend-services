package com.pawbridge.backend.community.internal.post.application

import com.pawbridge.backend.common.error.BusinessException

class PostSearchUnavailableException(cause: Throwable? = null) :
    BusinessException(503, "SEARCH_UNAVAILABLE", "검색 서비스를 사용할 수 없습니다.", cause)
