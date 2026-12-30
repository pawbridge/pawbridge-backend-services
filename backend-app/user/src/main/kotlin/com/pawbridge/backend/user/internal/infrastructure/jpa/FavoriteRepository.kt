package com.pawbridge.backend.user.internal.infrastructure.jpa

import org.springframework.data.repository.Repository

interface FavoriteRepository : Repository<Favorite, Long> {
    fun existsByUserIdAndAnimalId(userId: Long, animalId: Long): Boolean
}
