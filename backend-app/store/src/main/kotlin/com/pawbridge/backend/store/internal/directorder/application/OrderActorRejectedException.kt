package com.pawbridge.backend.store.internal.directorder.application

import com.pawbridge.backend.common.error.BusinessException

/** 현재 회원이 주문 기능을 쓸 수 없을 때(탈퇴, 정지 등). */
class OrderActorRejectedException : BusinessException(403, "STORE_ACCESS_DENIED", "접근 권한이 없습니다.")
