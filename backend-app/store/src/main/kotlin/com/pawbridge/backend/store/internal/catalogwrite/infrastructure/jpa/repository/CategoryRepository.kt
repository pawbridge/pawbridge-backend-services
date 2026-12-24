package com.pawbridge.backend.store.internal.catalogwrite.infrastructure.jpa.repository

import com.pawbridge.backend.store.internal.memberread.infrastructure.jpa.model.Category
import com.pawbridge.backend.store.internal.memberread.infrastructure.jpa.model.ProductStatus
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.Optional

// Nullable parameter: Spring Data rejects null for non-null Kotlin parameters, which the Java interface accepted.
interface CategoryRepository : JpaRepository<Category, Long> {
    fun findByName(name: String?): Optional<Category>

    fun existsByName(name: String?): Boolean

    fun existsByNameAndIdNot(name: String?, id: Long?): Boolean

    /** 이 카테고리를 쓰는 상품 중 [status]가 아닌 것이 있는지. */
    @Query("SELECT count(p) > 0 FROM Product p WHERE p.category.id = :categoryId AND p.status <> :status")
    fun isUsedByProductsOtherThan(@Param("categoryId") categoryId: Long, @Param("status") status: ProductStatus): Boolean

    /** [status]인 상품에서 이 카테고리 연결을 비운다. 영속성 문맥을 거치지 않는 일괄 수정이다. */
    @Modifying
    @Query("UPDATE Product p SET p.category = null WHERE p.category.id = :categoryId AND p.status = :status")
    fun clearCategoryOf(@Param("categoryId") categoryId: Long, @Param("status") status: ProductStatus): Int
}
