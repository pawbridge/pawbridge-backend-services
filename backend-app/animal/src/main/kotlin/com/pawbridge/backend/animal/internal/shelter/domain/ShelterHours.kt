package com.pawbridge.backend.animal.internal.shelter.domain

/**
 * 같은 시설의 등록 건들을 모아 정한 운영시간([ShelterPublicHours.assemble]의 결과).
 * 시각은 "HH:MM"이고 값이 없는 칸은 null이다. 휴무 요일은 월요일부터 공휴일 순이고, 연중무휴면 [yearRound]가 true다.
 */
data class ShelterHours(
    val weekdayOpen: String?,
    val weekdayClose: String?,
    val weekendOpen: String?,
    val weekendClose: String?,
    val closedDays: List<String>,
    val yearRound: Boolean,
)
