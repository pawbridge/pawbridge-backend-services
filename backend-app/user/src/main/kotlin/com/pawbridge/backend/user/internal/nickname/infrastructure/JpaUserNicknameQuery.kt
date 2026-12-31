package com.pawbridge.backend.user.internal.nickname.infrastructure

import com.pawbridge.backend.user.api.UserNicknameQuery
import com.pawbridge.backend.user.internal.infrastructure.jpa.UserRepository
import org.springframework.transaction.support.TransactionOperations

class JpaUserNicknameQuery(
    private val users: UserRepository,
    private val readOnlyTransaction: TransactionOperations,
) : UserNicknameQuery {

    override fun findNicknames(userIds: Collection<Long>): Map<Long, String> =
        readOnlyTransaction.execute { users.findNicknames(userIds) }!!.associate { it.userId to it.nickname }
}
