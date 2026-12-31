package com.pawbridge.backend.boot.configuration

import com.pawbridge.backend.user.internal.statistics.application.SignupStatisticsQuery
import com.pawbridge.backend.user.internal.statistics.infrastructure.JpaSignupStatisticsQuery
import com.pawbridge.backend.user.internal.statistics.web.SignupStatisticsController
import jakarta.persistence.EntityManager
import java.time.Clock
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.transaction.support.TransactionTemplate

@Configuration(proxyBeanMethods = false)
@Import(ServiceClockConfiguration::class)
class SignupStatisticsReadConfiguration {
    @Bean
    fun signupStatisticsQuery(
        @Qualifier("sharedEntityManager") entities: EntityManager,
        @Qualifier("sharedReadOnlyTransaction") transaction: TransactionTemplate,
        @Qualifier("serviceClock") clock: Clock,
    ): SignupStatisticsQuery {
        return JpaSignupStatisticsQuery(entities, transaction, clock)
    }

    @Bean
    fun signupStatisticsController(statistics: SignupStatisticsQuery): SignupStatisticsController {
        return SignupStatisticsController(statistics)
    }
}
