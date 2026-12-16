package com.pawbridge.backend.payment.internal.confirmation.application

import com.pawbridge.backend.common.error.BusinessException

/** The order is not PENDING; raised before the provider is contacted. */
class PaymentOrderNotPayableException :
    BusinessException(409, "PAYMENT_ORDER_NOT_PAYABLE", "결제 대기 상태의 주문만 결제할 수 있습니다.")
