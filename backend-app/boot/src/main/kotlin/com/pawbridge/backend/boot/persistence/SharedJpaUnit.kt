package com.pawbridge.backend.boot.persistence

import jakarta.persistence.EntityManagerFactory
import org.springframework.orm.jpa.JpaTransactionManager
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter
import javax.sql.DataSource

/**
 * JDBC에서 옮겨 오는 모듈들이 함께 쓸 JPA 설정. 아직 앱에 등록하지 않았고, 첫 모듈을 옮길 때 빈으로 만든다.
 *
 * 앱 전체가 EntityManagerFactory 하나를 쓴다. 둘로 나누면 모듈을 넘는 한 트랜잭션 안에서 한쪽 엔티티가 그 트랜잭션에
 * 묶이지 않는다. 그래서 엔티티 이름은 앱 전체에서 겹치면 안 되고, 스키마는 엔티티마다 `@Table(schema = ...)`로 적는다.
 *
 * `hibernate.jdbc.time_zone`은 일부러 넣지 않는다. 값을 넣으면 한국 시각인 [java.time.LocalDateTime]이 저장될 때 옮겨진다.
 */
object SharedJpaUnit {
    fun entityManagerFactory(source: DataSource, vararg entities: String): LocalContainerEntityManagerFactoryBean {
        val factory = LocalContainerEntityManagerFactoryBean()
        factory.setDataSource(source)
        factory.setPersistenceUnitName("pawbridge")
        factory.setManagedTypes(PersistenceManagedTypes.of(*entities))
        factory.jpaVendorAdapter = HibernateJpaVendorAdapter()
        factory.setJpaPropertyMap(
            mapOf(
                "hibernate.dialect" to ServicePostgreSQLDialect::class.java.name,
                "hibernate.boot.allow_jdbc_metadata_access" to false,
                "hibernate.hbm2ddl.auto" to "none",
                "jakarta.persistence.schema-generation.database.action" to "none",
                "hibernate.physical_naming_strategy" to
                    "org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy",
                "jakarta.persistence.query.timeout" to QUERY_TIMEOUT_MILLIS,
            ),
        )
        return factory
    }

    fun transactionManager(factory: EntityManagerFactory): JpaTransactionManager {
        val manager = JpaTransactionManager(factory)
        manager.defaultTimeout = TRANSACTION_TIMEOUT_SECONDS
        return manager
    }

    /** 트랜잭션 밖의 조회에만 쓰인다. 트랜잭션 안에서는 Spring이 쿼리마다 트랜잭션의 남은 시간을 대신 넣는다. */
    private const val QUERY_TIMEOUT_MILLIS = 5_000
    private const val TRANSACTION_TIMEOUT_SECONDS = 15
}
