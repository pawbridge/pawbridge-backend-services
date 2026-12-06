package com.pawbridge.backend.animal.internal.discovery.application

import com.pawbridge.backend.common.error.BusinessException

class SearchProjectionPendingException : BusinessException(503, "SEARCH_PROJECTION_PENDING", "검색 정보를 갱신 중입니다. 잠시 후 다시 시도해주세요")
