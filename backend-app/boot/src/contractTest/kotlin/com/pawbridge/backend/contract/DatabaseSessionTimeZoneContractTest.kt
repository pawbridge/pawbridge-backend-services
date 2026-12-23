package com.pawbridge.backend.contract

import java.time.Clock
import java.time.Duration
import java.time.LocalDateTime
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.jdbc.core.JdbcTemplate

/**
 * The application pool and the service clock must tell the same Korean wall-clock time whatever zone the JVM
 * runs in. It runs in both contract tasks (UTC and Asia/Seoul): the driver would otherwise copy the JVM zone
 * into the database session, so SQL that stores `CURRENT_TIMESTAMP` would follow the JVM instead.
 */
@Tag("timezone-sensitive")
class DatabaseSessionTimeZoneContractTest : ContractTestBase() {
    @Autowired
    @Qualifier("dataSource")
    private lateinit var pool: DataSource

    @Autowired
    @Qualifier("serviceClock")
    private lateinit var clock: Clock

    @Test
    fun `JVM 시간대와 무관하게__애플리케이션 풀의 연결을 쓰면__세션 시간대가 한국이고 DB 시계와 서비스 시계가 같은 시각을 준다`() {
        // given
        val jdbc = JdbcTemplate(pool)

        // when
        val sessionZone = jdbc.queryForObject("SHOW TimeZone", String::class.java)
        val databaseNow = jdbc.queryForObject("SELECT CAST(CURRENT_TIMESTAMP AS timestamp)", LocalDateTime::class.java)!!
        val serviceNow = LocalDateTime.now(clock)

        // then
        assertThat(sessionZone).isEqualTo("Asia/Seoul")
        assertThat(Duration.between(databaseNow, serviceNow).abs()).isLessThan(Duration.ofSeconds(30))
    }
}
