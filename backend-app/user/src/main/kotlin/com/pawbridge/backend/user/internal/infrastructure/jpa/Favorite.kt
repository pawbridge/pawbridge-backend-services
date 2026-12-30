package com.pawbridge.backend.user.internal.infrastructure.jpa

import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table

/** 회원이 즐겨찾기한 동물. */
@Entity
@Table(schema = "pawbridge_user", name = "favorites")
class Favorite(
    @Id
    val favoriteId: Long,
    val userId: Long,
    val animalId: Long,
)
