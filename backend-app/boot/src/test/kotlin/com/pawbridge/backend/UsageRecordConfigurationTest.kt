package com.pawbridge.backend

import com.fasterxml.jackson.databind.ObjectMapper
import com.pawbridge.backend.boot.configuration.UsageRecordConfiguration
import com.pawbridge.backend.boot.configuration.VisitCollectionConfiguration
import com.pawbridge.backend.community.internal.usage.application.UsageRecorder
import com.pawbridge.backend.community.internal.usage.web.UsageRecordController
import com.pawbridge.backend.community.internal.visit.application.VisitIdentity
import com.pawbridge.backend.user.api.ContactMemberQuery
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.support.JdbcTransactionManager
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.Base64

class UsageRecordConfigurationTest {
    @ParameterizedTest
    @CsvSource("false, 86400", "true, 15552000")
    fun `이용 기록을 켜거나 껐을 때__조립하면__켰을 때만 받는 주소가 생기고 방문자 쿠키가 180일이 된다`(enabled: Boolean, seconds: Long) {
        // given
        val midnight = Instant.parse("2026-12-30T15:00:00Z")

        // when
        inputs("pawbridge.usage-records.enabled=$enabled", "pawbridge.visits.collection-enabled=true").run { context ->
            // then
            assertThat(context).hasNotFailed()
            assertThat(context.getBeansOfType(UsageRecordController::class.java)).hasSize(if (enabled) 1 else 0)
            assertThat(context.getBeansOfType(UsageRecorder::class.java)).hasSize(if (enabled) 1 else 0)
            val scheduled = context.getBean(ScheduledAnnotationBeanPostProcessor::class.java).scheduledTasks.map { it.toString() }
            assertThat(scheduled.filter { it.contains("UsageRecordCleanup") }).hasSize(if (enabled) 1 else 0)
            val issued = context.getBean(VisitIdentity::class.java).initialize(null, midnight)!!
            assertThat(issued.maxAgeSeconds).isEqualTo(seconds)
            assertThat(LocalDate.parse(issued.value.split(".")[1])).isEqualTo(LocalDate.of(2026, 12, 31))
        }
    }

    @Test
    fun `방문 집계가 꺼진 채 이용 기록만 켰을 때__조립하면__이유를 알리고 실패한다`() {
        // given
        val runner = inputs("pawbridge.usage-records.enabled=true", "pawbridge.visits.collection-enabled=false")

        // when
        runner.run { context ->
            // then
            assertThat(context.startupFailure)
                .hasRootCauseMessage("Usage records require pawbridge.visits.collection-enabled=true.")
        }
    }

    private fun inputs(vararg properties: String): ApplicationContextRunner =
        ApplicationContextRunner()
            .withUserConfiguration(VisitCollectionConfiguration::class.java, UsageRecordConfiguration::class.java)
            .withPropertyValues(
                "pawbridge.visits.enabled=true",
                "pawbridge.visits.signing-key=" + Base64.getEncoder().encodeToString(ByteArray(32)),
                *properties,
            )
            .withInitializer { context ->
                context.beanFactory.registerSingleton("writeDataSource", Any())
                context.beanFactory.registerSingleton("writeJdbc", mockk<JdbcTemplate>())
                context.beanFactory.registerSingleton("writeTransactionManager", mockk<JdbcTransactionManager>())
                context.beanFactory.registerSingleton("readClock", Clock.systemUTC())
                context.beanFactory.registerSingleton("serviceClock", Clock.systemUTC())
                context.beanFactory.registerSingleton("objectMapper", ObjectMapper())
                context.beanFactory.registerSingleton("contactMembers", mockk<ContactMemberQuery>())
            }
}
