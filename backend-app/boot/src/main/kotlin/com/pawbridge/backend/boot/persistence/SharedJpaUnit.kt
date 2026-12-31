package com.pawbridge.backend.boot.persistence

import jakarta.persistence.EntityManagerFactory
import org.springframework.orm.jpa.EntityManagerHolder
import org.springframework.orm.jpa.JpaTransactionManager
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionSynchronizationManager
import javax.sql.DataSource

/**
 * JDBC에서 옮겨 오는 모듈들이 함께 쓰는 JPA 설정. 빈은 `SharedJpaConfiguration`이 만든다.
 *
 * 옮긴 모듈은 모두 EntityManagerFactory 하나를 쓴다. 둘로 나누면 모듈을 넘는 한 트랜잭션 안에서 한쪽 엔티티가 그 트랜잭션에
 * 묶이지 않는다. 그래서 엔티티 이름은 앱 전체에서 겹치면 안 되고, 스키마는 엔티티마다 `@Table(schema = ...)`로 적는다.
 *
 * 지금의 JDBC 트랜잭션 안에서 이 설정의 EntityManager로 저장하면 오류 없이 저장되지 않는다. 그 트랜잭션에 묶이지 않기
 * 때문이다. 그래서 바깥 트랜잭션부터 이쪽으로 옮긴다.
 *
 * 이 설정의 트랜잭션 안에서 `JdbcTemplate`으로 읽고 쓰는 것은 함께 커밋되고 함께 롤백된다. 하지만 안쪽 코드가 JDBC 트랜잭션
 * 관리자로 트랜잭션을 열면, 그 트랜잭션이 끝날 때 바깥에서 한 일까지 오류 없이 커밋되어 바깥을 롤백해도 남는다. 그런 안쪽
 * 코드는 바깥과 같은 변경에서 함께 옮긴다.
 *
 * `hibernate.jdbc.time_zone`은 일부러 넣지 않는다. 값을 넣으면 한국 시각인 [java.time.LocalDateTime]이 저장될 때 옮겨진다.
 * 아직 UTC로 저장하는 표(상점, 결제, 동물)는 저장된 값을 한국 시각으로 바꾸기 전에 옮기면 9시간 어긋난다.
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
        val manager = DeadlineKeepingTransactionManager(factory)
        manager.defaultTimeout = TRANSACTION_TIMEOUT_SECONDS
        return manager
    }

    /**
     * 트랜잭션 밖에서 실행한 쿼리에만 쓰인다. 트랜잭션 안에서는 Spring이 쿼리마다 트랜잭션의 남은 시간을 대신 넣는다.
     * `em.find`는 쿼리가 아니라서 트랜잭션 밖이면 제한이 없다. 조회도 트랜잭션 안에서 한다.
     */
    private const val QUERY_TIMEOUT_MILLIS = 5_000
    private const val TRANSACTION_TIMEOUT_SECONDS = 15
}

/**
 * 트랜잭션이 끝나 갈 때 시작한 쿼리도 제한 시간에 끊기게 하고, JDBC 트랜잭션 안에서는 열리지 않는 트랜잭션 관리자.
 *
 * Spring은 남은 시간을 밀리초로 넘기고 Hibernate는 이를 초로 반올림한다. 0.5초보다 적게 남으면 0이 되는데, JDBC에서 0은
 * 제한 없음이라 잠긴 행을 끝없이 기다린다. 넘기는 시간에 0.499초를 더하면 정확한 올림이 되어 적어도 1초가 된다. 제한 시간이 지난
 * 뒤의 쿼리는 Hibernate가 따로 재는 시간으로 거부하므로, 더한 시간 때문에 새 쿼리가 시작되지는 않는다.
 * 다만 제한 시간이 지난 직후 0.5초 동안은 예외가 Spring의 `TransactionTimedOutException`이 아니라 Hibernate의
 * `TransactionException`이다. 앞의 예외를 잡는 코드를 옮길 때 확인한다.
 *
 * JDBC 트랜잭션 안에서 열면 Spring은 DB에 연결하지 못했을 때와 같은 `CannotCreateTransactionException`을 낸다. DB 장애를
 * 기본값으로 넘기는 코드가 잘못된 호출까지 숨기지 않도록, DB 오류가 아닌 예외로 먼저 거부한다.
 */
private class DeadlineKeepingTransactionManager(factory: EntityManagerFactory) : JpaTransactionManager(factory) {
    override fun doBegin(transaction: Any, definition: TransactionDefinition) {
        val source = dataSource
        if (source != null && TransactionSynchronizationManager.hasResource(source)) {
            throw IllegalStateException("JDBC 트랜잭션 안에서는 공용 JPA 트랜잭션을 열 수 없습니다. 바깥 트랜잭션부터 옮기세요.")
        }
        super.doBegin(transaction, definition)
        val seconds = determineTimeout(definition)
        if (seconds != TransactionDefinition.TIMEOUT_DEFAULT) {
            val holder = TransactionSynchronizationManager.getResource(obtainEntityManagerFactory()) as EntityManagerHolder
            holder.setTimeoutInMillis(seconds * 1_000L + ROUNDING_MILLIS)
        }
    }

    private companion object {
        const val ROUNDING_MILLIS = 499L
    }
}
