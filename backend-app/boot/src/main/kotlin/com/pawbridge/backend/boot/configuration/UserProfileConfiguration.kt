package com.pawbridge.backend.boot.configuration

import com.pawbridge.backend.user.internal.profile.application.UserProfileQuery
import com.pawbridge.backend.user.internal.profile.infrastructure.JpaUserProfileQuery
import com.pawbridge.backend.user.internal.profile.web.AdminUserDetailController
import com.pawbridge.backend.user.internal.profile.web.UserProfileController
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.transaction.support.TransactionTemplate

@Configuration(proxyBeanMethods = false)
class UserProfileConfiguration {
    @Bean
    fun userProfileQuery(
        @Qualifier("sharedEntityManager") entities: EntityManager,
        @Qualifier("sharedReadOnlyTransaction") transaction: TransactionTemplate,
    ): UserProfileQuery {
        return JpaUserProfileQuery(entities, transaction)
    }

    @Bean
    fun userProfileController(profiles: UserProfileQuery): UserProfileController {
        return UserProfileController(profiles)
    }

    @Bean
    fun adminUserDetailController(profiles: UserProfileQuery): AdminUserDetailController {
        return AdminUserDetailController(profiles)
    }
}
