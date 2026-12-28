package com.pawbridge.backend.boot.configuration

import com.pawbridge.backend.user.internal.adminupdate.application.AdminUserUpdate
import com.pawbridge.backend.user.internal.adminupdate.infrastructure.JdbcAdminUserUpdate
import com.pawbridge.backend.user.internal.adminupdate.web.AdminUserUpdateController
import com.pawbridge.backend.user.internal.session.application.UserSessionRevoker
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.support.JdbcTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock

@Configuration(proxyBeanMethods = false)
@Import(ServiceClockConfiguration::class)
class AdminUserUpdateConfiguration {
    /** With auth sessions disabled there are no refreshable sessions to revoke on a demotion. */
    @Bean
    fun adminUserUpdate(
        @Qualifier("writeJdbc") jdbc: JdbcTemplate,
        @Qualifier("writeTransactionManager") manager: JdbcTransactionManager,
        sessions: ObjectProvider<UserSessionRevoker>,
        @Qualifier("serviceClock") clock: Clock,
    ): AdminUserUpdate {
        val transaction = TransactionTemplate(manager)
        transaction.timeout = 15
        val revoker: UserSessionRevoker = sessions.getIfAvailable { UserSessionRevoker.NONE }
        return JdbcAdminUserUpdate(jdbc, transaction, clock, revoker)
    }

    @Bean
    fun adminUserUpdateController(members: AdminUserUpdate): AdminUserUpdateController {
        return AdminUserUpdateController(members)
    }
}
