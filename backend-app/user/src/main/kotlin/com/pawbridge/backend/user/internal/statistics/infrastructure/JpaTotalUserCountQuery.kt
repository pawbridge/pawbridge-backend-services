package com.pawbridge.backend.user.internal.statistics.infrastructure

import com.pawbridge.backend.user.internal.infrastructure.jpa.UserRepository
import com.pawbridge.backend.user.internal.statistics.application.TotalUserCountQuery
import org.springframework.transaction.support.TransactionOperations

class JpaTotalUserCountQuery(
    private val users: UserRepository,
    private val readOnlyTransaction: TransactionOperations,
) : TotalUserCountQuery {

    override fun count(): Long = readOnlyTransaction.execute { users.countUsers() }!!
}
