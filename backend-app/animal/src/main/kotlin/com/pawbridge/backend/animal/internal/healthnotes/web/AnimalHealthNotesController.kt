@file:Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")

package com.pawbridge.backend.animal.internal.healthnotes.web

import com.pawbridge.backend.animal.internal.healthnotes.application.AnimalHealthNotes
import com.pawbridge.backend.animal.internal.healthnotes.application.HealthExpression
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController

/** 동물 상세 화면의 '특징' 칸에서 누를 수 있는 건강 표현과 풀이. */
@RestController
class AnimalHealthNotesController(
    private val healthNotes: AnimalHealthNotes,
) {
    // java.lang.Long인 이유는 AnimalRecommendationController와 같다(공백 경로 값을 처리 전에 거절).
    @GetMapping("/api/v1/animals/{id}/health-notes")
    fun read(@PathVariable("id") id: java.lang.Long): List<HealthExpression> = healthNotes.read(id.toLong())
}
