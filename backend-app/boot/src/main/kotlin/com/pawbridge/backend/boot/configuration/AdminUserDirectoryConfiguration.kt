package com.pawbridge.backend.boot.configuration

import com.pawbridge.backend.user.internal.directory.application.UserDirectoryQuery
import com.pawbridge.backend.user.internal.directory.infrastructure.JpaUserDirectoryQuery
import com.pawbridge.backend.user.internal.directory.web.AdminUserDirectoryController
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.transaction.support.TransactionTemplate

@Configuration(proxyBeanMethods = false)
class AdminUserDirectoryConfiguration {
    @Bean
    fun userDirectoryQuery(
        @Qualifier("sharedEntityManager") entities: EntityManager,
        @Qualifier("sharedReadOnlyTransaction") transaction: TransactionTemplate,
    ): UserDirectoryQuery {
        return JpaUserDirectoryQuery(entities, transaction)
    }

    @Bean
    fun adminUserDirectoryController(users: UserDirectoryQuery): AdminUserDirectoryController {
        return AdminUserDirectoryController(users)
    }
}
