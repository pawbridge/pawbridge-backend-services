package com.pawbridge.backend.contract

import com.pawbridge.backend.store.internal.memberread.infrastructure.jpa.model.QProduct.product
import com.pawbridge.backend.store.internal.memberread.infrastructure.jpa.model.QProductSKU.productSKU
import com.pawbridge.backend.store.internal.memberread.infrastructure.jpa.model.QWishlist.wishlist
import com.querydsl.jpa.impl.JPAQueryFactory
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier

/** 빌드가 엔티티에서 만든 Q클래스로 쓴 조회가 실제 PostgreSQL에서 도는지 본다. */
class StoreQuerydslContractTest : JpaContractBase() {
    @Autowired
    @Qualifier("storeDirectOrderEntityManager")
    private lateinit var entities: EntityManager

    @Test
    fun `내 찜과 남의 찜이 있을 때__Q클래스로 세 표를 이어 조회하면__내 찜의 상품 이름과 값만 최신순으로 준다`() {
        // given
        seedProduct(PRODUCT, "사료")
        seedSku(SKU, PRODUCT, price = 3_000)
        seedSku(SKU + 1, PRODUCT, price = 9_000)
        seedWishlist(7_920_001, ME, SKU, createdAt = "2026-03-01 00:00:01")
        seedWishlist(7_920_002, ME, SKU + 1, createdAt = "2026-03-01 00:00:02")
        seedWishlist(7_920_003, ME + 1, SKU)

        // when
        val mine = JPAQueryFactory(entities).select(product.name, productSKU.price).from(wishlist)
            .join(wishlist.sku, productSKU).join(productSKU.product, product)
            .where(wishlist.userId.eq(ME)).orderBy(wishlist.createdAt.desc())
            .fetch()
            .map { it.get(product.name) to it.get(productSKU.price) }

        // then
        assertThat(mine).isEqualTo(listOf("사료" to 9_000L, "사료" to 3_000L))
    }

    private companion object {
        const val ME = 7_920_101L
        const val PRODUCT = 7_920_201L
        const val SKU = 7_920_301L
    }
}
