package com.pawbridge.backend.store.internal.orderadministration.application

import com.pawbridge.backend.common.error.BusinessException

/** 관리자가 조회한 주문이 없을 때. */
class AdminOrderNotFoundException : BusinessException(404, "ORDER_NOT_FOUND", "주문을 찾을 수 없습니다.")
