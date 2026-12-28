package com.pawbridge.backend.store.internal.catalogwrite.infrastructure

import com.pawbridge.backend.store.internal.application.StoreConflictException
import com.pawbridge.backend.store.internal.application.StoreInvalidRequestException
import com.pawbridge.backend.store.internal.catalogwrite.infrastructure.jpa.repository.CategoryRepository
import com.pawbridge.backend.store.internal.catalogwrite.web.CategoryCreateRequest
import com.pawbridge.backend.store.internal.catalogwrite.web.CategoryResponse
import com.pawbridge.backend.store.internal.catalogwrite.web.CategoryUpdateRequest
import com.pawbridge.backend.store.internal.infrastructure.StoreConstraintViolations
import com.pawbridge.backend.store.internal.memberread.infrastructure.jpa.model.Category
import com.pawbridge.backend.store.internal.memberread.infrastructure.jpa.model.ProductStatus
import jakarta.persistence.EntityManager
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory
import org.springframework.transaction.support.TransactionOperations

/** Original CategoryService create/update/delete on the existing Store writer; responses are built inside the writer TX. */
class JpaCatalogCategories internal constructor(
    private val categories: CategoryRepository,
    private val writes: TransactionOperations,
) {

    constructor(sharedWriter: EntityManager, writes: TransactionOperations) : this(
        JpaRepositoryFactory(sharedWriter).getRepository(CategoryRepository::class.java),
        writes,
    )

    fun createCategory(request: CategoryCreateRequest): CategoryResponse =
        writes.execute {
            JpaCatalogProducts.requireWriter()
            var parent: Category? = null
            val parentId = request.parentId
            if (parentId != null) {
                parent = categories.findById(parentId)
                    .orElseThrow { StoreInvalidRequestException("Parent category not found") }
            }
            // 흔한 이름 충돌은 DB까지 보내지 않는다. 제약에 걸리면 SQL 오류가 ERROR로 남아 경보가 울린다.
            // 확인 뒤 다른 요청이 먼저 저장하는 경쟁은 StoreConstraintConflictTranslator가 같은 409로 바꾼다.
            if (categories.existsByName(request.name)) {
                throw StoreConflictException(StoreConflictException.Conflict.CATEGORY_NAME_ALREADY_EXISTS)
            }
            val category = Category.builder()
                .name(request.name)
                .description(request.description)
                .parent(parent)
                .build()
            categories.save(category)
            CategoryResponse.from(category)
        }!!

    fun deleteCategory(categoryId: Long?) {
        writes.executeWithoutResult {
            JpaCatalogProducts.requireWriter()
            val category = categories.findById(
                categoryId ?: throw StoreInvalidRequestException("The given id must not be null"),
            )
                .orElseThrow { StoreInvalidRequestException("Category not found: $categoryId") }
            if (category.children.isNotEmpty()) {
                throw StoreConflictException(StoreConflictException.Conflict.CATEGORY_HAS_CHILDREN)
            }
            // 상품은 지워도 행이 남아(삭제 상태) 카테고리를 계속 붙잡는다. 삭제 상태가 아닌 상품(숨김, 품절 포함)이
            // 쓰면 거절하고, 삭제된 상품만 쓰면 그 연결을 비운 뒤 지운다. 비운 연결은 되찾을 수 없어, 삭제된 상품을
            // 상태 수정으로 되살리면 카테고리가 빈 채로 돌아온다. 사전 확인은 흔한 경우를 DB 거절(ERROR 로그와 경보)
            // 없이 답하려는 것이다.
            val id = category.id!!
            if (categories.isUsedByProductsOtherThan(id, ProductStatus.DELETED)) {
                throw StoreConflictException(StoreConflictException.Conflict.CATEGORY_IN_USE)
            }
            categories.clearCategoryOf(id, ProductStatus.DELETED)
            categories.delete(category)
            // 확인 뒤에 다른 요청이 상품을 붙이면 DB가 삭제를 막는다. 커밋 때가 아니라 여기서 밀어 넣어야
            // 그 거절이 카테고리 삭제에서 났다는 것을 알고 같은 409로 바꿀 수 있다.
            try {
                categories.flush()
            } catch (failure: RuntimeException) {
                if (StoreConstraintViolations.CATEGORY_REFERENCE in StoreConstraintViolations.of(failure)) {
                    throw StoreConflictException(StoreConflictException.Conflict.CATEGORY_IN_USE, failure)
                }
                throw failure
            }
        }
    }

    fun updateCategory(categoryId: Long?, request: CategoryUpdateRequest): CategoryResponse =
        writes.execute {
            JpaCatalogProducts.requireWriter()
            val category = categories.findById(
                categoryId ?: throw StoreInvalidRequestException("The given id must not be null"),
            )
                .orElseThrow { StoreInvalidRequestException("Category not found: $categoryId") }
            var newParent: Category? = null
            val parentId = request.parentId
            if (parentId != null) {
                if (parentId == categoryId) {
                    throw StoreInvalidRequestException("카테고리는 자기 자신을 부모로 가질 수 없습니다.")
                }
                newParent = categories.findById(parentId)
                    .orElseThrow { StoreInvalidRequestException("Parent category not found: $parentId") }
                if (isDescendant(category, newParent)) {
                    throw StoreInvalidRequestException("자신의 하위 카테고리를 부모로 지정할 수 없습니다.")
                }
            }
            // 흔한 이름 충돌은 DB까지 보내지 않는다. update가 빈 이름을 무시하므로 실제로 바뀔 이름만 확인한다.
            val name = category.nameAfterUpdate(request.name)
            if (name != null && categories.existsByNameAndIdNot(name, categoryId)) {
                throw StoreConflictException(StoreConflictException.Conflict.CATEGORY_NAME_ALREADY_EXISTS)
            }
            category.update(request.name, request.description, newParent)
            CategoryResponse.from(category)
        }!!

    private companion object {
        private fun isDescendant(parent: Category, target: Category): Boolean {
            if (parent.children.isEmpty()) {
                return false
            }
            for (child in parent.children) {
                if (child.id!! == target.id) {
                    return true
                }
                if (isDescendant(child, target)) {
                    return true
                }
            }
            return false
        }
    }
}
