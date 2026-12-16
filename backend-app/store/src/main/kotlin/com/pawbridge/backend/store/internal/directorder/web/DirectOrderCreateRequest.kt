package com.pawbridge.backend.store.internal.directorder.web

import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Positive

class DirectOrderCreateRequest {
    @field:NotNull(message = "상품 옵션을 선택해 주세요.")
    @field:Positive(message = "상품 옵션이 올바르지 않습니다.")
    var skuId: Long? = null
        private set

    @field:NotNull(message = "수량을 입력해 주세요.")
    @field:Positive(message = "수량은 1개 이상이어야 합니다.")
    var quantity: Int? = null
        private set

    var receiverName: String? = null
        private set

    var receiverPhone: String? = null
        private set

    var deliveryAddress: String? = null
        private set

    var deliveryMessage: String? = null
        private set
}
