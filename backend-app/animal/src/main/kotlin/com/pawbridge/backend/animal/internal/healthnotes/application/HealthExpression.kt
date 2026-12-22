package com.pawbridge.backend.animal.internal.healthnotes.application

/** 공고에 적힌 그대로의 건강 표현([text])과 그 풀이. 파이썬이 고른 순서와 글자를 그대로 전달한다. */
@JvmRecord
data class HealthExpression(
    val text: String,
    val notes: List<HealthNote>,
)

@JvmRecord
data class HealthNote(
    val id: String,
    val title: String,
    val summary: List<String>,
    val cautions: List<String>,
    val askShelter: List<String>,
    val sources: List<HealthNoteSource>,
)

@JvmRecord
data class HealthNoteSource(
    val org: String,
    val title: String,
    val url: String,
    val checkedAt: String,
    val language: String,
)
