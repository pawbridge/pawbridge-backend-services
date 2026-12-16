package com.pawbridge.backend.store.internal.catalog.application

import com.pawbridge.backend.common.error.BusinessException

/** 상품 검색 문서가 아직 준비되지 않았거나 검색 질의가 실패했을 때. 잠시 뒤 다시 시도하면 되므로 503이다. */
class CatalogSearchUnavailableException(cause: Throwable? = null) :
    BusinessException(503, "CATALOG_SEARCH_UNAVAILABLE", "검색 서비스를 준비 중입니다. 잠시 후 다시 시도해 주세요.", cause)
