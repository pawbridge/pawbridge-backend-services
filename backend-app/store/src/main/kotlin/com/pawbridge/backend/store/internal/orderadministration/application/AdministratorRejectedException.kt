package com.pawbridge.backend.store.internal.orderadministration.application

import com.pawbridge.backend.common.error.BusinessException

/** DB 기준으로 현재 회원이 주문을 관리할 수 없을 때. */
class AdministratorRejectedException : BusinessException(403, "STORE_ACCESS_DENIED", "접근 권한이 없습니다.")
