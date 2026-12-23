package com.pawbridge.backend.boot.configuration

import com.fasterxml.jackson.databind.ObjectMapper
import com.pawbridge.backend.animal.internal.discovery.application.AnimalDiscovery
import com.pawbridge.backend.animal.internal.healthnotes.application.AnimalHealthNotes
import com.pawbridge.backend.animal.internal.healthnotes.infrastructure.PythonHealthNoteReader
import com.pawbridge.backend.animal.internal.healthnotes.web.AnimalHealthNotesController
import feign.Client
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/** 챗봇과 같은 파이썬 서비스를 쓰고 공고 상세에만 나오므로, 새 설정 없이 두 기능이 켜져 있을 때 함께 켜진다. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(
    name = ["pawbridge.animal-chatbot.enabled", "pawbridge.animal-discovery.enabled"],
    havingValue = "true",
)
@ConditionalOnExpression("'postgresql'.equals('\${pawbridge.animal-query.backend:}')")
class AnimalHealthNotesConfiguration {
    @Bean
    fun animalHealthNotes(
        animals: AnimalDiscovery,
        @Value("\${python-ai-service.url}") pythonUrl: String,
        @Value("\${python-ai-service.internal-api-key:}") internalKey: String,
        mapper: ObjectMapper,
    ): AnimalHealthNotes {
        return AnimalHealthNotes(animals, PythonHealthNoteReader(pythonUrl, internalKey, mapper, Client.Default(null, null)))
    }

    @Bean
    fun animalHealthNotesController(healthNotes: AnimalHealthNotes): AnimalHealthNotesController {
        return AnimalHealthNotesController(healthNotes)
    }
}
