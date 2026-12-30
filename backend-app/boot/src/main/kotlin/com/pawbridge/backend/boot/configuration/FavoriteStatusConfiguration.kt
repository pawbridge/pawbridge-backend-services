package com.pawbridge.backend.boot.configuration

import com.pawbridge.backend.user.internal.favorite.application.FavoriteStatusQuery
import com.pawbridge.backend.user.internal.favorite.infrastructure.JpaFavoriteStatusQuery
import com.pawbridge.backend.user.internal.favorite.web.FavoriteStatusController
import com.pawbridge.backend.user.internal.infrastructure.jpa.FavoriteRepository
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.transaction.support.TransactionTemplate

@Configuration(proxyBeanMethods = false)
class FavoriteStatusConfiguration {
    @Bean
    fun favoriteStatusQuery(
        favorites: FavoriteRepository,
        @Qualifier("sharedReadOnlyTransaction") transaction: TransactionTemplate,
    ): FavoriteStatusQuery {
        return JpaFavoriteStatusQuery(favorites, transaction)
    }

    @Bean
    fun favoriteStatusController(favorites: FavoriteStatusQuery): FavoriteStatusController {
        return FavoriteStatusController(favorites)
    }
}
