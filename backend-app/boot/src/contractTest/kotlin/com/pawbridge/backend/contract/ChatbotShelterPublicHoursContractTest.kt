package com.pawbridge.backend.contract

import com.pawbridge.backend.animal.internal.chatbot.infrastructure.dto.ShelterPublicHours
import com.pawbridge.backend.animal.internal.command.infrastructure.repository.ShelterPublicInformationRepository
import com.pawbridge.backend.animal.internal.command.infrastructure.repository.ShelterRegistration
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory
import org.springframework.orm.jpa.JpaTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/** 챗봇이 실제 shelter_public_information 표(jsonb)를 읽기 전용 JPA 엔티티로 읽는지 본다. */
// Animal JPA 저장소는 JPA 계약 시험 컨텍스트(JpaContractBase)에만 조립된다.
class ChatbotShelterPublicHoursContractTest : JpaContractBase() {
    @Autowired
    @Qualifier("animalCommandRepositoryFactory")
    private lateinit var repositories: JpaRepositoryFactory

    @Autowired
    @Qualifier("animalCommandJpaTransactionManager")
    private lateinit var jpaManager: JpaTransactionManager

    private lateinit var information: ShelterPublicInformationRepository

    @BeforeEach
    fun seed() {
        information = repositories.getRepository(ShelterPublicInformationRepository::class.java)
        seedShelter(1)
        seedShelter(2)
        seedShelter(3)
    }

    @Test
    fun `수집된 행이 있는 보호소와 없는 보호소일 때__등록 건으로 읽으면__있는 쪽만 운영시간 칸을 채운다`() {
        // given
        execute(
            "INSERT INTO pawbridge_animal.shelter_public_information(shelter_id, details, collected_at) VALUES " +
                "(1, '{\"phone\":\"02-111-2222\",\"weekdayOpen\":\"09:00\",\"weekdayClose\":\"18:00\"," +
                "\"closedDays\":\"일요일+공휴일\",\"latitude\":37.5,\"longitude\":127.0,\"sourceUpdatedDate\":\"2026-01-02\"}'::jsonb, " +
                "'2026-11-11 11:45:00'), " +
                "(3, '{\"weekdayOpen\":\"10:00\",\"weekdayClose\":\"17:00\"}'::jsonb, '2026-11-11 11:45:00')",
        )
        val reads = TransactionTemplate(jpaManager)
        reads.isReadOnly = true

        // when
        val collected = reads.execute {
            information.findByShelterIdIn(setOf(1L, 2L)).map { row -> ShelterPublicHours.fromDetails(row.details) }
        }
        val none = reads.execute { information.findByShelterIdIn(setOf(2L)) }

        // then
        assertThat(collected).containsExactly(ShelterPublicHours("09:00", "18:00", null, null, "일요일+공휴일"))
        assertThat(none).isEmpty()
    }

    @Test
    fun `보호소 표에 등록 건이 있을 때__등록 건 목록을 읽으면__같은 시설을 가리는 칸을 그대로 돌려준다`() {
        // given
        execute("UPDATE pawbridge_animal.shelters SET phone = NULL, address = NULL WHERE id = 3")
        val reads = TransactionTemplate(jpaManager)
        reads.isReadOnly = true

        // when
        val registrations = reads.execute { information.findShelterRegistrations() }

        // then
        assertThat(registrations).containsExactlyInAnyOrder(
            ShelterRegistration(1, "보호소 1", "02-000-0000", "서울특별시 강남구"),
            ShelterRegistration(2, "보호소 2", "02-000-0000", "서울특별시 강남구"),
            ShelterRegistration(3, "보호소 3", null, null),
        )
    }
}
