package com.pawbridge.backend

import com.pawbridge.backend.animal.internal.shelter.infrastructure.JdbcShelterObservationRecorder
import com.pawbridge.backend.boot.configuration.PostWriteSettings
import com.pawbridge.backend.boot.configuration.ReadDatabaseSettings
import com.pawbridge.backend.boot.configuration.ShelterObservationConfiguration
import com.zaxxer.hikari.HikariDataSource
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.excludeRecords
import io.mockk.mockk
import io.mockk.verify
import jakarta.persistence.EntityManagerFactory
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.boot.test.context.runner.WebApplicationContextRunner
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.jdbc.support.JdbcTransactionManager
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler
import org.springframework.scheduling.config.CronTask
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Callable
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Supplier
import javax.sql.DataSource

@ExtendWith(OutputCaptureExtension::class)
class ShelterObservationConfigurationTest {
    @ParameterizedTest
    @ValueSource(strings = ["absent", "false", "yes", "on"])
    fun `일정 플래그가 없거나 true가 아닐 때__PostgreSQL 웹 컨텍스트를 구성하면__생산자와 스케줄러를 만들지 않는다`(
        flag: String,
    ) {
        // given
        var runner = WebApplicationContextRunner().withUserConfiguration(ShelterObservationConfiguration::class.java)
            .withPropertyValues(BACKEND)
        if (flag != "absent") {
            runner = runner.withPropertyValues("pawbridge.shelter-observations.schedule-enabled=$flag")
        }

        // when
        runner.run { context ->
            // then
            assertThat(context).hasNotFailed()
                .doesNotHaveBean(JdbcShelterObservationRecorder::class.java)
                .doesNotHaveBean(ShelterObservationConfiguration.ShelterObservationJob::class.java)
                .doesNotHaveBean(ThreadPoolTaskScheduler::class.java)
                .doesNotHaveBean(ScheduledAnnotationBeanPostProcessor::class.java)
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["absent", "elasticsearch"])
    fun `질의 백엔드가 없거나 다를 때__웹 일정을 켜면__생산자와 스케줄러를 만들지 않는다`(
        backend: String,
    ) {
        // given
        var runner = WebApplicationContextRunner().withUserConfiguration(ShelterObservationConfiguration::class.java)
            .withPropertyValues(ENABLED)
        if (backend != "absent") {
            runner = runner.withPropertyValues("pawbridge.animal-query.backend=$backend")
        }

        // when
        runner.run { context ->
            // then
            assertThat(context).hasNotFailed()
                .doesNotHaveBean(JdbcShelterObservationRecorder::class.java)
                .doesNotHaveBean(ThreadPoolTaskScheduler::class.java)
                .doesNotHaveBean(ScheduledAnnotationBeanPostProcessor::class.java)
        }
    }

    @Test
    fun `웹이 아닌 프로세스일 때__두 플래그가 모두 맞아도__생산자와 스케줄러를 만들지 않는다`() {
        // given
        val runner = ApplicationContextRunner().withUserConfiguration(ShelterObservationConfiguration::class.java)
            .withPropertyValues(ENABLED, BACKEND)

        // when
        runner.run { context ->
            // then
            assertThat(context).hasNotFailed()
                .doesNotHaveBean(JdbcShelterObservationRecorder::class.java)
                .doesNotHaveBean(ThreadPoolTaskScheduler::class.java)
                .doesNotHaveBean(ScheduledAnnotationBeanPostProcessor::class.java)
        }
    }

    @Test
    fun `실제 main과 명시적 관찰 설정이 주어졌을 때__구성하고 닫으면__시작 SQL 없이 단일 풀과 이름 있는 크론 하나로 구성된다`(
        output: CapturedOutput,
    ) {
        // given
        val values = F3TestInputs.values()
        values["PAWBRIDGE_DB_URL"] = "jdbc:postgresql://127.0.0.1:1/pawbridge_observation_synthetic"
        val read = ReadDatabaseSettings.fromEnvironment { name -> values[name] }
        val write = PostWriteSettings.fromEnvironment { name -> values[name] }
        // Exercise the actual cron property consumer, several days away from execution in every test run.
        val futureDate = LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(3)
        val futureCron = "0 0 4 " + futureDate.dayOfMonth + " " + futureDate.monthValue + " *"
        val schedulerRef = AtomicReference<ThreadPoolTaskScheduler>()
        val delayedRef = AtomicReference<ScheduledFuture<*>>()
        val poolsRef = AtomicReference<List<HikariDataSource>>()

        // when
        WebApplicationContextRunner()
            .withUserConfiguration(PawBridgeApplication::class.java, ShelterObservationConfiguration::class.java)
            .withInitializer { context ->
                context.beanFactory.registerSingleton("readDatabaseSettings", read)
                context.beanFactory.registerSingleton("postWriteSettings", write)
            }
            .withPropertyValues(
                ENABLED,
                BACKEND,
                "pawbridge.shelter-observations.cron=$futureCron",
                "spring.sql.init.mode=never",
                "spring.jmx.enabled=false",
                "pawbridge.chat.enabled=false",
                "pawbridge.jobs.cleanup-enabled=false",
                "pawbridge.user-maintenance.enabled=false",
                "pawbridge.community-maintenance.enabled=false",
                "pawbridge.auth.google-enabled=false",
                "pawbridge.auth.sessions-enabled=false",
                "pawbridge.visits.enabled=false",
                "pawbridge.visits.collection-enabled=false",
                "pawbridge.animal-query.projection-schedule-enabled=false",
                "apms.batch.schedule-enabled=false",
                "apms-photo-archive.enabled=false",
                "tourapi.enabled=false",
                "tourapi.schedule-enabled=false",
                "lost-gallery-feed.enabled=false",
                "pawbridge.animal-lost-search.enabled=false",
                "pawbridge.home-videos.management-enabled=false",
            )
            .run { context ->
                // then
                assertThat(context).hasNotFailed()
                    .hasSingleBean(JdbcShelterObservationRecorder::class.java)
                    .hasSingleBean(ShelterObservationConfiguration.ShelterObservationJob::class.java)
                    .hasSingleBean(ThreadPoolTaskScheduler::class.java)
                assertThat(context.getBeansOfType(DataSource::class.java)).containsOnlyKeys("dataSource")
                assertThat(context.getBeansOfType(JdbcTransactionManager::class.java))
                    .containsOnlyKeys("transactionManager", "writeTransactionManager")
                assertThat(context.getBeansOfType(EntityManagerFactory::class.java)).containsOnlyKeys("sharedEntityManagerFactory")
                poolsRef.set(context.getBeansOfType(HikariDataSource::class.java).values.toList())
                poolsRef.get().forEach { pool ->
                    assertThat(pool.hikariPoolMXBean.totalConnections).isZero()
                    assertThat(pool.hikariPoolMXBean.activeConnections).isZero()
                }
                val scheduler = context.getBean("shelterObservationScheduler", ThreadPoolTaskScheduler::class.java)
                schedulerRef.set(scheduler)
                assertThat(scheduler.threadNamePrefix).isEqualTo("shelter-observation-")
                assertThat(scheduler.submit(Callable { Thread.currentThread().isDaemon }).get(2, TimeUnit.SECONDS)).isTrue()
                assertThat(scheduler.scheduledThreadPoolExecutor.corePoolSize).isEqualTo(1)
                assertThat(scheduler.scheduledThreadPoolExecutor.continueExistingPeriodicTasksAfterShutdownPolicy).isFalse()
                assertThat(scheduler.scheduledThreadPoolExecutor.executeExistingDelayedTasksAfterShutdownPolicy).isFalse()
                assertThat(context.beanFactory.getDependenciesForBean("shelterObservationScheduler"))
                    .contains("dataSource", "shelterObservationRecorder")
                val tasks = context.getBean(ScheduledAnnotationBeanPostProcessor::class.java).scheduledTasks
                assertThat(tasks).hasSize(1)
                assertThat(tasks.iterator().next().task).isInstanceOf(CronTask::class.java)
                assertThat((tasks.iterator().next().task as CronTask).expression).isEqualTo(futureCron)
                val metadata = ShelterObservationConfiguration.ShelterObservationJob::class.java.getMethod("record")
                    .getAnnotation(Scheduled::class.java)
                assertThat(metadata.cron).isEqualTo("\${pawbridge.shelter-observations.cron:0 0 4 * * *}")
                assertThat(metadata.zone).isEqualTo("Asia/Seoul")
                assertThat(metadata.scheduler).isEqualTo("shelterObservationScheduler")
                scheduler.schedule(
                    Runnable {
                        throw IllegalStateException(
                            "synthetic-private-observation-SQL",
                            RuntimeException("synthetic-private-cause"),
                        )
                    },
                    Instant.now(),
                ).get(5, TimeUnit.SECONDS)
                assertThat(output.all).contains("Shelter daily observation failed (IllegalStateException)")
                    .doesNotContain("synthetic-private-observation-SQL", "synthetic-private-cause")
                delayedRef.set(
                    scheduler.scheduleWithFixedDelay(
                        Runnable { throw AssertionError("Delayed probe must be cancelled") },
                        Instant.now().plusSeconds(60),
                        Duration.ofSeconds(60),
                    ),
                )
                assertThat(output.all).doesNotContain("Shelter daily observations recorded:")
            }

        // then
        assertThat(delayedRef.get().isCancelled).isTrue()
        assertThat(schedulerRef.get().scheduledThreadPoolExecutor.isTerminated).isTrue()
        assertThat(poolsRef.get()).hasSize(1).allSatisfy { pool -> assertThat(pool.isClosed).isTrue() }
    }

    @Test
    fun `다른 writer 트랜잭션 매니저가 주어졌을 때__관찰을 켜면__커넥션을 빌리기 전에 거부한다`() {
        // given
        val source = mockk<DataSource>()
        val other = mockk<DataSource>()

        // Spring registers the mocks as beans and may call hashCode(); that is not a data access.
        excludeRecords {
            source.hashCode()
            other.hashCode()
        }

        // when
        WebApplicationContextRunner().withUserConfiguration(ShelterObservationConfiguration::class.java)
            .withBean("writeDataSource", DataSource::class.java, Supplier { source })
            .withBean("writeTransactionManager", JdbcTransactionManager::class.java, Supplier { JdbcTransactionManager(other) })
            .withPropertyValues(ENABLED, BACKEND)
            .run { context ->
                // then
                assertThat(context).hasFailed()
                assertThat(context.startupFailure).hasRootCauseInstanceOf(IllegalArgumentException::class.java)
                    .hasStackTraceContaining("Shelter observations require the shared writer transaction manager")
                confirmVerified(source, other)
            }
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `기록기가 성공하거나 실패할 때__예약 어댑터가 실행되면__한 번 호출하고 실패는 그대로 전달한다`(
        fails: Boolean,
    ) {
        // given
        val recorder = mockk<JdbcShelterObservationRecorder>()
        val failure = IllegalStateException("synthetic-observation-unavailable")
        val job = ShelterObservationConfiguration.ShelterObservationJob(recorder)

        if (fails) {
            every { recorder.recordToday() } throws failure
        } else {
            every { recorder.recordToday() } returns 3
        }

        // when
        val thrown = runCatching { job.record() }.exceptionOrNull()

        // then
        if (fails) {
            assertThat(thrown).isSameAs(failure)
        } else {
            assertThat(thrown).isNull()
        }
        verify(exactly = 1) { recorder.recordToday() }
        confirmVerified(recorder)
    }

    companion object {
        private const val ENABLED = "pawbridge.shelter-observations.schedule-enabled=true"
        private const val BACKEND = "pawbridge.animal-query.backend=postgresql"
    }
}
