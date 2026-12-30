package com.pawbridge.backend.user.internal.directory.infrastructure

import com.pawbridge.backend.user.internal.application.UserInvalidRequestException
import com.pawbridge.backend.user.internal.directory.application.UserDirectoryQuery
import com.pawbridge.backend.user.internal.directory.application.UserDirectoryQuery.Order
import com.pawbridge.backend.user.internal.directory.application.UserDirectoryQuery.Request
import com.pawbridge.backend.user.internal.directory.application.UserDirectoryQuery.Slice
import com.pawbridge.backend.user.internal.infrastructure.jpa.QUser.user
import com.pawbridge.backend.user.internal.profile.infrastructure.USER_PROFILE
import com.querydsl.core.types.OrderSpecifier
import com.querydsl.core.types.dsl.BooleanExpression
import com.querydsl.core.types.dsl.ComparableExpressionBase
import com.querydsl.core.types.dsl.StringPath
import com.querydsl.jpa.impl.JPAQueryFactory
import jakarta.persistence.EntityManager
import org.springframework.dao.InvalidDataAccessApiUsageException
import org.springframework.transaction.support.TransactionOperations
import java.beans.Introspector

class JpaUserDirectoryQuery(
    entities: EntityManager,
    private val readOnlyTransaction: TransactionOperations,
) : UserDirectoryQuery {
    private val queries = JPAQueryFactory(entities)

    override fun page(keyword: String?, role: String?, request: Request): Slice {
        return readOnlyTransaction.execute {
            if (request.offset() > Integer.MAX_VALUE) {
                throw InvalidDataAccessApiUsageException("Page offset exceeds Integer.MAX_VALUE (2147483647)")
            }
            val orders = request.orders().map { sort(it) }.toTypedArray()
            val conditions = arrayOf(matches(keyword), role?.let { user.role.eq(it) })
            val content = queries.select(USER_PROFILE).from(user).where(*conditions).orderBy(*orders)
                .limit(request.size().toLong()).offset(request.offset())
                .fetch()
            // 첫 쪽이거나 내용이 있는 쪽이 덜 찼으면 마지막 쪽이므로 전체 수를 따로 세지 않는다.
            val total = if (content.size < request.size() && (request.number() == 0 || !content.isEmpty())) {
                request.offset() + content.size
            } else {
                queries.select(user.count()).from(user).where(*conditions).fetchOne()!!
            }
            Slice(content, total)
        }!!
    }

    private companion object {
        private val SORT_PATHS: Map<String, ComparableExpressionBase<*>> = mapOf(
            "userId" to user.userId,
            "email" to user.email,
            "name" to user.name,
            "nickname" to user.nickname,
            "provider" to user.provider,
            "role" to user.role,
            "createdAt" to user.createdAt,
        )
        private val STRING_SORTS: Set<String> = setOf("email", "name", "nickname", "provider")

        private fun matches(keyword: String?): BooleanExpression? {
            if (keyword.isNullOrEmpty()) {
                return null
            }
            // 검색어의 %와 _는 예전부터 와일드카드로 쓰이므로 그대로 둔다. contains로 바꾸면 보통 글자가 된다.
            val pattern = "%$keyword%"
            return user.email.likeIgnoreCase(pattern)
                .or(user.name.likeIgnoreCase(pattern))
                .or(user.nickname.likeIgnoreCase(pattern))
        }

        private fun sort(order: Order): OrderSpecifier<*> {
            val property = Introspector.decapitalize(order.property)
            val path = SORT_PATHS[property] ?: throw UserInvalidRequestException("지원하지 않는 정렬 기준입니다.")
            val key = if (order.ignoreCase && STRING_SORTS.contains(property)) (path as StringPath).lower() else path
            return if (order.ascending) key.asc() else key.desc()
        }
    }
}
