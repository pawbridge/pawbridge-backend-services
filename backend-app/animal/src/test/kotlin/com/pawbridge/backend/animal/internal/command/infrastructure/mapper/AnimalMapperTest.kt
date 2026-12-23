package com.pawbridge.backend.animal.internal.command.infrastructure.mapper

import com.pawbridge.backend.animal.internal.command.infrastructure.entity.Animal
import com.pawbridge.backend.animal.internal.command.infrastructure.enums.AnimalStatus
import com.pawbridge.backend.animal.internal.command.infrastructure.enums.Species
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class AnimalMapperTest {
    @Test
    fun `UTC로는 전날이고 한국 시각으로는 새해 첫날일 때__상세 응답을 만들면__한국 연도로 나이를 계산한다`() {
        // given
        val newYearInSeoul = Clock.fixed(Instant.parse("2029-12-31T15:30:00Z"), ZoneId.of("Asia/Seoul"))
        val animal = Animal.builder().id(1L).species(Species.DOG).status(AnimalStatus.PROTECT).birthYear(2025).build()

        // when
        val response = AnimalMapper(newYearInSeoul).toDetailResponse(animal)

        // then
        assertThat(response.age).isEqualTo(5)
    }

    @Test
    fun `출생 연도가 없을 때__상세 응답을 만들면__나이를 비워 둔다`() {
        // given
        val clock = Clock.fixed(Instant.parse("2029-12-31T15:30:00Z"), ZoneId.of("Asia/Seoul"))
        val animal = Animal.builder().id(1L).species(Species.DOG).status(AnimalStatus.PROTECT).build()

        // when
        val response = AnimalMapper(clock).toDetailResponse(animal)

        // then
        assertThat(response.age).isNull()
    }
}
