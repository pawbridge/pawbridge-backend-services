package com.pawbridge.backend

import com.fasterxml.jackson.databind.ObjectMapper
import com.pawbridge.backend.animal.internal.discovery.application.AnimalDiscovery
import com.pawbridge.backend.animal.internal.healthnotes.web.AnimalHealthNotesController
import com.pawbridge.backend.boot.configuration.AnimalHealthNotesConfiguration
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import java.util.function.Supplier

class AnimalHealthNotesConfigurationTest {
    private val runner = ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(PropertyPlaceholderAutoConfiguration::class.java))
        .withUserConfiguration(AnimalHealthNotesConfiguration::class.java)
        .withBean(AnimalDiscovery::class.java, Supplier { mockk<AnimalDiscovery>() })
        .withBean(ObjectMapper::class.java, Supplier { ObjectMapper() })
        .withPropertyValues(
            "pawbridge.animal-chatbot.enabled=true",
            "pawbridge.animal-discovery.enabled=true",
            "pawbridge.animal-query.backend=postgresql",
            "python-ai-service.url=https://fixture.example.invalid",
        )

    @Test
    fun `챗봇과 공고 조회가 켜져 있을 때__조립하면__새 설정 없이 풀이 조회도 생긴다`() {
        runner.run { context -> assertThat(context).hasSingleBean(AnimalHealthNotesController::class.java) }
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "pawbridge.animal-chatbot.enabled=false",
            "pawbridge.animal-discovery.enabled=false",
            "pawbridge.animal-query.backend=other",
        ],
    )
    fun `필요한 기능 하나가 꺼져 있을 때__조립하면__풀이 조회를 만들지 않는다`(off: String) {
        runner.withPropertyValues(off).run { context ->
            assertThat(context).hasNotFailed().doesNotHaveBean(AnimalHealthNotesController::class.java)
        }
    }
}
