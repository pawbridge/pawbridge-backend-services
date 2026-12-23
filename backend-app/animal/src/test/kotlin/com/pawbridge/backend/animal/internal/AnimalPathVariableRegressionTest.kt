package com.pawbridge.backend.animal.internal

import com.pawbridge.backend.animal.internal.discovery.application.AnimalDiscovery
import com.pawbridge.backend.animal.internal.discovery.web.AnimalDiscoveryController
import com.pawbridge.backend.animal.internal.healthnotes.application.AnimalHealthNotes
import com.pawbridge.backend.animal.internal.healthnotes.web.AnimalHealthNotesController
import com.pawbridge.backend.animal.internal.recommendation.application.AnimalRecommendations
import com.pawbridge.backend.animal.internal.recommendation.web.AnimalRecommendationController
import com.pawbridge.backend.animal.internal.shelter.application.ShelterReads
import com.pawbridge.backend.animal.internal.shelter.web.ShelterReadController
import io.mockk.confirmVerified
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.bind.MissingPathVariableException

/**
 * Locks in the Java behaviour of animal path variables after the Java to Kotlin conversion.
 *
 * A Kotlin `@PathVariable id: Long?` makes Spring treat the variable as optional, so a blank
 * segment (`/%20`) reached the service as null. The Java original declared a required boxed
 * `Long`, which fails with [MissingPathVariableException] before the handler runs. Every path
 * variable of the controllers below must keep that behaviour.
 *
 * Standalone MockMvc with mocked services only. 오류 응답 본문은 boot 공통 어드바이스가 만들므로 여기서는
 * 서비스 호출 전에 이 예외로 멈추는지만 본다. It does not cover the servlet container, the security filter
 * chain or error dispatch.
 */
class AnimalPathVariableRegressionTest {
    private val animals = mockk<AnimalDiscovery>()
    private val recommendations = mockk<AnimalRecommendations>()
    private val shelters = mockk<ShelterReads>()

    private lateinit var discoveryMvc: MockMvc
    private lateinit var recommendationMvc: MockMvc
    private lateinit var shelterMvc: MockMvc

    @BeforeEach
    fun setUp() {
        discoveryMvc = MockMvcBuilders
            .standaloneSetup(AnimalDiscoveryController(animals))
            .build()
        recommendationMvc = MockMvcBuilders
            .standaloneSetup(AnimalRecommendationController(recommendations))
            .build()
        shelterMvc = MockMvcBuilders
            .standaloneSetup(ShelterReadController(shelters))
            .build()
    }

    // AnimalDiscoveryController

    @Test
    fun `공백 동물 ID가 주어졌을 때__동물 상세를 조회하면__서비스 호출 없이 경로 변수 누락 오류로 실패한다`() {
        // given
        // when
        val result = discoveryMvc.perform(get("/api/v1/animals/{id}", BLANK_SEGMENT)).andReturn()

        // then
        assertMissingPathVariable(result)
        confirmVerified(animals)
    }

    // AnimalRecommendationController

    @Test
    fun `공백 동물 ID가 주어졌을 때__유사 동물을 조회하면__서비스 호출 없이 경로 변수 누락 오류로 실패한다`() {
        // given
        // when
        val result = recommendationMvc.perform(get("/api/v1/animals/{id}/similar", BLANK_SEGMENT)).andReturn()

        // then
        assertMissingPathVariable(result)
        confirmVerified(recommendations)
    }

    // AnimalHealthNotesController

    @Test
    fun `공백 동물 ID가 주어졌을 때__건강 표현 풀이를 조회하면__서비스 호출 없이 경로 변수 누락 오류로 실패한다`() {
        // given
        val healthNotes = mockk<AnimalHealthNotes>()
        val mvc = MockMvcBuilders.standaloneSetup(AnimalHealthNotesController(healthNotes)).build()

        // when
        val result = mvc.perform(get("/api/v1/animals/{id}/health-notes", BLANK_SEGMENT)).andReturn()

        // then
        assertMissingPathVariable(result)
        confirmVerified(healthNotes)
    }

    // ShelterReadController

    @Test
    fun `공백 보호소 ID가 주어졌을 때__보호소 상세를 조회하면__서비스 호출 없이 경로 변수 누락 오류로 실패한다`() {
        // given
        // when
        val result = shelterMvc.perform(get("/api/v1/shelters/{id}", BLANK_SEGMENT)).andReturn()

        // then
        assertMissingPathVariable(result)
        confirmVerified(shelters)
    }

    // helpers

    /** Java original: MissingPathVariableException as the resolved exception, before the handler runs. */
    private fun assertMissingPathVariable(result: MvcResult) {
        assertThat(result.resolvedException).isInstanceOf(MissingPathVariableException::class.java)
    }

    companion object {
        /** Expanded into the URI template, so it reaches Spring as the blank segment `%20`. */
        private const val BLANK_SEGMENT = " "
    }
}
