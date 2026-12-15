package com.pawbridge.backend.animal.internal.command.infrastructure.repository

/** 보호소 등록 건 하나에서 같은 시설인지 가리는 데 쓰는 칸만 읽은 것. */
data class ShelterRegistration(
    val id: Long,
    val name: String?,
    val phone: String?,
    val address: String?,
)
