package com.pawbridge.backend.animal.internal.healthnotes.application

import com.pawbridge.backend.animal.internal.discovery.application.AnimalDiscovery
import com.pawbridge.backend.animal.internal.discovery.application.AnimalDiscovery.Species
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class AnimalHealthNotesTest {
    private val animals = mockk<AnimalDiscovery>()
    private val reader = mockk<HealthNoteReader>()
    private val healthNotes = AnimalHealthNotes(animals, reader)

    @Test
    fun `개나 고양이 공고에 특이사항이 있을 때__풀이를 읽으면__원문과 종을 넘겨 받은 결과를 그대로 돌려준다`() {
        // given
        val expressions = listOf(HealthExpression("사상충(-)", listOf()))
        animal(Species.CAT, "사상충(-), 순함")
        every { reader.read("사상충(-), 순함", "CAT") } returns expressions

        // when
        val actual = healthNotes.read(7)

        // then
        assertThat(actual).isEqualTo(expressions)
    }

    @ParameterizedTest
    @CsvSource("DOG,", "DOG,' '", "ETC,피부병")
    fun `특이사항이 비었거나 개와 고양이가 아닐 때__풀이를 읽으면__파이썬을 부르지 않고 빈 목록을 돌려준다`(
        species: Species,
        notice: String?,
    ) {
        // given
        animal(species, notice)

        // when
        val actual = healthNotes.read(7)

        // then
        assertThat(actual).isEmpty()
        confirmVerified(reader)
    }

    private fun animal(species: Species, notice: String?) {
        val details = mockk<AnimalDiscovery.Details>()
        every { details.species } returns species
        every { details.specialMark } returns notice
        every { animals.findById(7) } returns details
    }
}
