package com.pawbridge.backend.boot.configuration

import com.fasterxml.jackson.databind.ObjectMapper
import com.pawbridge.backend.community.internal.usage.application.UsageRecorder
import com.pawbridge.backend.community.internal.usage.infrastructure.JdbcUsageRecordStore
import com.pawbridge.backend.community.internal.usage.infrastructure.JdbcUsageRecorder
import com.pawbridge.backend.community.internal.usage.web.UsageRecordController
import com.pawbridge.backend.community.internal.visit.application.VisitIdentity
import com.pawbridge.backend.user.api.ContactMemberQuery
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.DependsOn
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.support.JdbcTransactionManager
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.util.ErrorHandler
import java.time.Clock

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "pawbridge.usage-records", name = ["enabled"], havingValue = "true", matchIfMissing = false)
class UsageRecordConfiguration(
    @Value("\${pawbridge.visits.collection-enabled:false}") visitsEnabled: Boolean,
) {
    init {
        // 방문자 쿠키를 방문 집계와 함께 쓴다.
        if (!visitsEnabled) {
            throw IllegalStateException("Usage records require pawbridge.visits.collection-enabled=true.")
        }
    }

    @Bean
    fun usageRecorder(
        @Qualifier("writeJdbc") jdbc: JdbcTemplate,
        @Qualifier("writeTransactionManager") manager: JdbcTransactionManager,
        @Qualifier("serviceClock") clock: Clock,
        identity: VisitIdentity,
        members: ContactMemberQuery,
        json: ObjectMapper,
    ): UsageRecorder {
        val transaction = TransactionTemplate(manager)
        transaction.timeout = 5
        return JdbcUsageRecorder(JdbcUsageRecordStore(jdbc, json), identity, members, clock, transaction)
    }

    @Bean
    fun usageRecordController(
        recorder: UsageRecorder,
        @Value("\${pawbridge.visits.allowed-origins:https://www.pawbridge.kr}") origins: String,
    ): UsageRecordController = UsageRecordController(recorder, origins)

    @Bean
    @DependsOn("writeDataSource")
    fun usageRecordScheduler(): ThreadPoolTaskScheduler {
        val scheduler = ThreadPoolTaskScheduler()
        scheduler.poolSize = 1
        scheduler.setThreadNamePrefix("usage-record-")
        scheduler.setAcceptTasksAfterContextClose(false)
        scheduler.setWaitForTasksToCompleteOnShutdown(false)
        scheduler.setRemoveOnCancelPolicy(true)
        scheduler.setAwaitTerminationSeconds(5)
        scheduler.setErrorHandler(
            ErrorHandler { failure -> log.warn("Usage record cleanup failed ({})", failure.javaClass.simpleName) },
        )
        return scheduler
    }

    @Bean
    fun usageRecordCleanup(recorder: UsageRecorder): UsageRecordCleanup = UsageRecordCleanup(recorder)

    class UsageRecordCleanup(private val recorder: UsageRecorder) {
        @Scheduled(scheduler = "usageRecordScheduler", initialDelay = 300_000, fixedDelay = 3_600_000)
        fun cleanup() = recorder.cleanup()
    }

    private companion object {
        private val log = LoggerFactory.getLogger(UsageRecordConfiguration::class.java)
    }
}
