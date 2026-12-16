package com.pawbridge.backend.store.internal.directorder.infrastructure

import com.pawbridge.backend.store.internal.application.StoreInvalidRequestException
import com.pawbridge.backend.store.internal.directorder.infrastructure.jpa.repository.ProductRepository
import com.pawbridge.backend.store.internal.directorder.infrastructure.jpa.repository.ProductSKURepository
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class JpaStockAdjustmentsTest {
    private val skus: ProductSKURepository = mockk<ProductSKURepository>()
    private val subject = JpaStockAdjustments(mockk<ProductRepository>(), skus, mockk<ProductSnapshots>())

    @ParameterizedTest
    @ValueSource(strings = ["zero", "missing"])
    fun `수량이 0이거나 없는 SKU일 때__주문하며 재고를 줄이면__400 입력 오류로 거절한다`(kind: String) {
        // given
        every { skus.findProductIdsBySkuIdIn(any()) } returns listOf()
        val quantities: Map<Long?, Int?> = if (kind == "zero") mapOf(80L to 0) else mapOf(80L to 1)

        // when
        val thrown = assertThatThrownBy { subject.decreaseStocks(quantities) }

        // then
        thrown.isInstanceOf(StoreInvalidRequestException::class.java)
    }

    @ParameterizedTest
    @ValueSource(strings = ["zero", "missing"])
    fun `저장된 주문 항목의 수량이 0이거나 SKU가 없을 때__결제 거절로 재고를 되돌리면__입력 오류가 아닌 내부 오류다`(kind: String) {
        // given
        every { skus.findProductIdsBySkuIdIn(any()) } returns listOf()
        val quantities: Map<Long?, Int?> = if (kind == "zero") mapOf(80L to 0) else mapOf(80L to 1)

        // when
        val thrown = assertThatThrownBy { subject.increaseStocks(quantities) }

        // then
        thrown.isInstanceOf(IllegalStateException::class.java)
    }
}
