package com.pawbridge.backend.boot.configuration

import com.pawbridge.backend.user.internal.infrastructure.jpa.UserRepository
import com.pawbridge.backend.user.internal.statistics.application.TotalUserCountQuery
import com.pawbridge.backend.user.internal.statistics.infrastructure.JpaTotalUserCountQuery
import com.pawbridge.backend.user.internal.statistics.web.TotalUserCountController
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.transaction.support.TransactionTemplate

@Configuration(proxyBeanMethods = false)
class TotalUserCountReadConfiguration {
    @Bean
    fun totalUserCountQuery(
        users: UserRepository,
        @Qualifier("sharedReadOnlyTransaction") transaction: TransactionTemplate,
    ): TotalUserCountQuery {
        return JpaTotalUserCountQuery(users, transaction)
    }

    @Bean
    fun totalUserCountController(users: TotalUserCountQuery): TotalUserCountController {
        return TotalUserCountController(users)
    }
}
