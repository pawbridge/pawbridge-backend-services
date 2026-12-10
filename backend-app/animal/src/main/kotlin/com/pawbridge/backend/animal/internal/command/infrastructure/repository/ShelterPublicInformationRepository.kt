package com.pawbridge.backend.animal.internal.command.infrastructure.repository

import com.pawbridge.backend.animal.internal.command.infrastructure.entity.ShelterPublicInformation
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository

/** 보호소 공공정보 읽기 전용 저장소. 저장과 삭제는 수집기만 하므로 조회 메서드만 연다. */
interface ShelterPublicInformationRepository : Repository<ShelterPublicInformation, Long> {
    /** 주어진 보호소들 가운데 수집된 공공정보가 있는 것만 돌려준다. */
    fun findByShelterIdIn(shelterIds: Collection<Long>): List<ShelterPublicInformation>

    /** 모든 보호소 등록 건의 이름, 전화, 주소. 같은 시설을 가리는 데만 쓴다(운영 366건). */
    @Query(
        "select new com.pawbridge.backend.animal.internal.command.infrastructure.repository.ShelterRegistration(" +
            "s.id, s.name, s.phone, s.address) from Shelter s",
    )
    fun findShelterRegistrations(): List<ShelterRegistration>
}
