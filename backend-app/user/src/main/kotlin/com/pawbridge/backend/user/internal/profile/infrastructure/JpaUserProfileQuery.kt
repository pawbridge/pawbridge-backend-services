package com.pawbridge.backend.user.internal.profile.infrastructure

import com.pawbridge.backend.user.internal.infrastructure.jpa.QUser.user
import com.pawbridge.backend.user.internal.profile.application.UserNotFoundException
import com.pawbridge.backend.user.internal.profile.application.UserProfile
import com.pawbridge.backend.user.internal.profile.application.UserProfileQuery
import com.querydsl.jpa.impl.JPAQueryFactory
import jakarta.persistence.EntityManager
import org.springframework.transaction.support.TransactionOperations

class JpaUserProfileQuery(
    entities: EntityManager,
    private val readOnlyTransaction: TransactionOperations,
) : UserProfileQuery {
    private val queries = JPAQueryFactory(entities)

    override fun require(userId: Long): UserProfile =
        readOnlyTransaction.execute {
            queries.select(USER_PROFILE).from(user).where(user.userId.eq(userId)).fetchOne()
                ?: throw UserNotFoundException()
        }!!
}
