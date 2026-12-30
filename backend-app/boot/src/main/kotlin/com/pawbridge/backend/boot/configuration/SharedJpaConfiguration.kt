package com.pawbridge.backend.boot.configuration

import com.pawbridge.backend.boot.persistence.SharedJpaUnit
import com.pawbridge.backend.user.internal.infrastructure.jpa.ContactDeletion
import com.pawbridge.backend.user.internal.infrastructure.jpa.Favorite
import com.pawbridge.backend.user.internal.infrastructure.jpa.FavoriteRepository
import com.pawbridge.backend.user.internal.infrastructure.jpa.User
import com.pawbridge.backend.user.internal.infrastructure.jpa.UserRepository
import jakarta.persistence.EntityManager
import jakarta.persistence.EntityManagerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory
import org.springframework.orm.jpa.JpaTransactionManager
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean
import org.springframework.orm.jpa.SharedEntityManagerCreator
import org.springframework.transaction.support.TransactionTemplate
import javax.sql.DataSource

/**
 * JDBC에서 옮겨 온 모듈들이 함께 쓰는 JPA 빈. 새로 옮기는 엔티티는 [sharedEntityManagerFactory]에 더한다.
 *
 * JDBC 트랜잭션 안에서는 여기의 트랜잭션을 열 수 없다. 그래서 다른 모듈의 JDBC 트랜잭션 안에서 불리는 회원 조회
 * (`JdbcContactMemberQuery` 등)는 그 모듈을 옮길 때까지 JDBC로 둔다.
 */
@Configuration(proxyBeanMethods = false)
class SharedJpaConfiguration {
    @Bean
    fun sharedEntityManagerFactory(@Qualifier("dataSource") source: DataSource): LocalContainerEntityManagerFactoryBean {
        return SharedJpaUnit.entityManagerFactory(
            source,
            User::class.java.name,
            Favorite::class.java.name,
            ContactDeletion::class.java.name,
        )
    }

    @Bean
    fun sharedTransactionManager(
        @Qualifier("sharedEntityManagerFactory") factory: EntityManagerFactory,
    ): JpaTransactionManager {
        return SharedJpaUnit.transactionManager(factory)
    }

    @Bean
    fun sharedReadOnlyTransaction(
        @Qualifier("sharedTransactionManager") manager: JpaTransactionManager,
    ): TransactionTemplate {
        val transaction = TransactionTemplate(manager)
        transaction.isReadOnly = true
        transaction.timeout = 3
        return transaction
    }

    @Bean
    fun sharedEntityManager(@Qualifier("sharedEntityManagerFactory") factory: EntityManagerFactory): EntityManager {
        return SharedEntityManagerCreator.createSharedEntityManager(factory)
    }

    @Bean
    fun userRepository(@Qualifier("sharedEntityManager") entities: EntityManager): UserRepository {
        return JpaRepositoryFactory(entities).getRepository(UserRepository::class.java)
    }

    @Bean
    fun favoriteRepository(@Qualifier("sharedEntityManager") entities: EntityManager): FavoriteRepository {
        return JpaRepositoryFactory(entities).getRepository(FavoriteRepository::class.java)
    }
}
