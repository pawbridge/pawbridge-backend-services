package com.pawbridge.backend.user.internal.favorite.infrastructure

import com.pawbridge.backend.user.internal.favorite.application.FavoriteStatusQuery
import com.pawbridge.backend.user.internal.infrastructure.jpa.FavoriteRepository
import org.springframework.transaction.support.TransactionOperations

class JpaFavoriteStatusQuery(
    private val favorites: FavoriteRepository,
    private val readOnlyTransaction: TransactionOperations,
) : FavoriteStatusQuery {

    override fun isFavorite(userId: Long, animalId: Long): Boolean =
        readOnlyTransaction.execute { favorites.existsByUserIdAndAnimalId(userId, animalId) }!!
}
