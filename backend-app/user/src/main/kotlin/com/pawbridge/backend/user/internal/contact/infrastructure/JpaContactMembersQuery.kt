package com.pawbridge.backend.user.internal.contact.infrastructure

import com.pawbridge.backend.user.api.ContactMember
import com.pawbridge.backend.user.api.ContactMemberUnavailableException
import com.pawbridge.backend.user.api.ContactMembersQuery
import com.pawbridge.backend.user.internal.infrastructure.jpa.QContactDeletion.contactDeletion
import com.pawbridge.backend.user.internal.infrastructure.jpa.QUser.user
import com.querydsl.jpa.impl.JPAQueryFactory
import jakarta.persistence.EntityManager
import org.springframework.transaction.support.TransactionOperations

class JpaContactMembersQuery(
    entities: EntityManager,
    private val readOnlyTransaction: TransactionOperations,
) : ContactMembersQuery {
    private val queries = JPAQueryFactory(entities)

    override fun getAll(userIds: List<Long?>?): List<ContactMember> {
        if (userIds == null ||
            userIds.isEmpty() ||
            userIds.size > MAX_MEMBERS_PER_REQUEST ||
            userIds.any { userId -> userId == null || userId <= 0 }
        ) {
            throw IllegalArgumentException("회원 조회 범위를 확인해 주세요.")
        }
        val distinctIds = userIds.filterNotNull().distinct()
        try {
            val membersById = readOnlyTransaction.execute { find(distinctIds) }!!.associateBy { it.userId }
            return distinctIds.map { userId ->
                membersById[userId] ?: ContactMember(userId, WITHDRAWN_NICKNAME, false, false)
            }
        } catch (failure: RuntimeException) {
            throw ContactMemberUnavailableException(failure)
        }
    }

    private fun find(userIds: List<Long>): List<ContactMember> =
        queries.select(user.userId, user.nickname, contactDeletion.userId)
            .from(user)
            .leftJoin(contactDeletion).on(contactDeletion.userId.eq(user.userId))
            .where(user.userId.`in`(userIds))
            .fetch()
            .map { row ->
                val pending = row.get(contactDeletion.userId) != null
                ContactMember(
                    row.get(user.userId),
                    if (pending) WITHDRAWN_NICKNAME else row.get(user.nickname),
                    !pending,
                    pending,
                )
            }

    private companion object {
        private const val MAX_MEMBERS_PER_REQUEST = 21
        private const val WITHDRAWN_NICKNAME = "탈퇴한 회원"
    }
}
