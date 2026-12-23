package com.pawbridge.backend.animal.internal.healthnotes.application

import com.pawbridge.backend.animal.internal.discovery.application.AnimalDiscovery
import com.pawbridge.backend.animal.internal.discovery.application.AnimalDiscovery.Species

/** 공고의 특이사항에 적힌 건강 표현과 풀이를 읽는다. 풀이는 개와 고양이만 있다. */
class AnimalHealthNotes(
    private val animals: AnimalDiscovery,
    private val reader: HealthNoteReader,
) {
    fun read(animalId: Long): List<HealthExpression> {
        val animal = animals.findById(animalId)
        val species = animal.species
        val notice = animal.specialMark
        if (notice.isNullOrBlank() || (species != Species.DOG && species != Species.CAT)) {
            return listOf()
        }
        return reader.read(notice, species.name)
    }
}
