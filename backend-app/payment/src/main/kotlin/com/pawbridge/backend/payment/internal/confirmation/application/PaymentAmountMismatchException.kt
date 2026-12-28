package com.pawbridge.backend.payment.internal.confirmation.application

import com.pawbridge.backend.common.error.BusinessException

/** 요청한 결제 금액이 주문 금액과 다르다. 결제사를 부르기 전에 던진다. */
class PaymentAmountMismatchException :
    BusinessException(400, "PAYMENT_AMOUNT_MISMATCH", "결제 금액이 주문과 다릅니다.")
