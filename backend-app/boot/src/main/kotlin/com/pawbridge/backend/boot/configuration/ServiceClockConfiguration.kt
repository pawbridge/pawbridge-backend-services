package com.pawbridge.backend.boot.configuration

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock
import java.time.ZoneId

/**
 * The one clock of the service. PawBridge serves Korea only, so "now" and "today" are Korean wall-clock time
 * whatever zone the JVM happens to run in. Code that needs the current time takes this bean; it does not call
 * `now()` without a clock and it does not create a clock of its own (ClockUsagePolicyTest).
 *
 * The database session uses the same zone, see [ReadConfiguration.dataSource].
 */
@Configuration(proxyBeanMethods = false)
class ServiceClockConfiguration {
    @Bean
    fun serviceClock(): Clock {
        return Clock.system(ZoneId.of(SERVICE_ZONE))
    }

    companion object {
        /** The only place that names the service time zone. */
        const val SERVICE_ZONE: String = "Asia/Seoul"
    }
}
