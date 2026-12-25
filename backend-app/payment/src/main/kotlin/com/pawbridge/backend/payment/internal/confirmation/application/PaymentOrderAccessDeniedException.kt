package com.pawbridge.backend.payment.internal.confirmation.application

import com.pawbridge.backend.common.error.BusinessException

/** The verified member does not own the order, or no such order exists; raised before the provider is contacted. */
class PaymentOrderAccessDeniedException :
    BusinessException(403, "PAYMENT_ORDER_FORBIDDEN", "본인의 주문만 결제할 수 있습니다.")
