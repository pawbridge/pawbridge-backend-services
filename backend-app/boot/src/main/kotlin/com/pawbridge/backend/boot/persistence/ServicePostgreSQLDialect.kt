package com.pawbridge.backend.boot.persistence

import org.hibernate.LockOptions
import org.hibernate.boot.model.FunctionContributions
import org.hibernate.dialect.PostgreSQLDialect
import org.hibernate.dialect.PostgreSQLSqlAstTranslator
import org.hibernate.engine.spi.SessionFactoryImplementor
import org.hibernate.sql.ast.SqlAstTranslator
import org.hibernate.sql.ast.SqlAstTranslatorFactory
import org.hibernate.sql.ast.spi.StandardSqlAstTranslatorFactory
import org.hibernate.sql.ast.tree.Statement
import org.hibernate.sql.ast.tree.select.QuerySpec
import org.hibernate.sql.exec.spi.JdbcOperation
import org.hibernate.type.BasicType
import org.hibernate.type.StandardBasicTypes

/**
 * 지금 JDBC 코드가 쓰는 행 잠금과 PostgreSQL 함수를 JPA에서도 그대로 쓰게 하는 방언.
 *
 * Hibernate 기본값은 쓰기 잠금이 `FOR NO KEY UPDATE`라, 다른 트랜잭션이 그 행을 참조(`FOR KEY SHARE`)하는 동안에도
 * 잠금을 얻는다. 지금 JDBC 코드는 `FOR UPDATE`로 서로를 기다리게 하므로 같은 세기로 맞춘다. 읽기 잠금도 기본값
 * `FOR SHARE`는 그 행의 일반 수정까지 막아서, 지금 쓰는 `FOR KEY SHARE`로 맞춘다. 이미 JPA인 상점, 동물, 홈 영상 코드는
 * 기본값을 쓰고 있어, 이 방언으로 옮기면 쓰기 잠금이 더 세진다.
 */
class ServicePostgreSQLDialect : PostgreSQLDialect() {
    override fun getSqlAstTranslatorFactory(): SqlAstTranslatorFactory {
        return object : StandardSqlAstTranslatorFactory() {
            override fun <T : JdbcOperation> buildTranslator(
                sessionFactory: SessionFactoryImplementor,
                statement: Statement,
            ): SqlAstTranslator<T> = ServiceSqlTranslator(sessionFactory, statement)
        }
    }

    // 이미 읽은 엔티티를 em.lock으로 잠글 때는 위 변환기 대신 이 문자열이 쓰인다. 쓰기 잠금은 기본값이 이미 FOR UPDATE이다.
    override fun getReadLockString(timeout: Int): String = READ_LOCK + waitOption(timeout)

    // 네이티브 쿼리에 `org.hibernate.lockMode.<별칭>` 힌트를 주면 이 문자열이 쓰인다.
    override fun getReadLockString(aliases: String, timeout: Int): String = "$READ_LOCK of $aliases" + waitOption(timeout)

    private fun waitOption(timeout: Int): String = when (timeout) {
        LockOptions.NO_WAIT -> " nowait"
        LockOptions.SKIP_LOCKED -> " skip locked"
        else -> ""
    }

    /**
     * 검색 설정 이름 `simple`은 함수 안에 고정한다. QueryDSL은 상수도 바인드 값으로 보내는데, PostgreSQL은 문자열 값을
     * 검색 설정으로 받지 않는다. HQL과 QueryDSL 템플릿에서는 `tsvector_matches(...)`처럼 이름으로 바로 부른다.
     * `function('tsvector_matches', ...)`로 부르면 Hibernate가 아래 반환 형식을 쓰지 않아 조건절에서 오류가 난다.
     */
    override fun initializeFunctionRegistry(functionContributions: FunctionContributions) {
        super.initializeFunctionRegistry(functionContributions)
        val types = functionContributions.typeConfiguration.basicTypeRegistry
        val text = types.resolve(StandardBasicTypes.STRING)
        val number = types.resolve(StandardBasicTypes.DOUBLE)
        val truth = types.resolve(StandardBasicTypes.BOOLEAN)

        fun register(name: String, sql: String, result: BasicType<*>) {
            functionContributions.functionRegistry.registerPattern(name, sql, result)
        }
        register("simple_tsvector", "to_tsvector('simple',?1)", text)
        register("tsvector_weight", "setweight(?1,cast(?2 as \"char\"))", text)
        register("tsvector_concat", "(?1||?2)", text)
        register("simple_tsquery", "to_tsquery('simple',?1)", text)
        register("simple_plain_tsquery", "plainto_tsquery('simple',?1)", text)
        register("tsvector_matches", "(?1 @@ ?2)", truth)
        register("ts_rank", "ts_rank(?1,?2)", number)
        register("ts_rank_cd", "ts_rank_cd(?1,?2,?3)", number)
        // 이 두 함수는 돌려주는 값이 없어(void) 빈 문자열로 바꿔 읽는다.
        register("advisory_xact_lock", "cast(pg_advisory_xact_lock(?1,?2) as text)", text)
        register("advisory_xact_lock_shared", "cast(pg_advisory_xact_lock_shared(?1,?2) as text)", text)
    }

    private class ServiceSqlTranslator<T : JdbcOperation>(
        sessionFactory: SessionFactoryImplementor,
        statement: Statement,
    ) : PostgreSQLSqlAstTranslator<T>(sessionFactory, statement) {
        override fun getForUpdate(): String = " for update"

        override fun getForShare(timeoutMillis: Int): String = READ_LOCK

        /**
         * 바깥 조인, DISTINCT, 집계가 있는 조회에는 잠금을 붙일 수 없다. Hibernate 기본값은 읽은 엔티티를 나중에 따로
         * 잠그는 것이라, 번호 같은 값만 읽는 조회는 오류 없이 잠기지 않는다. 그래서 오류를 내게 한다. 바깥 조인은
         * `org.hibernate.lockMode.<별칭>` 힌트로 잠글 표를 정하면 된다. 즉시 읽는 관계나 엔티티 그래프 때문에 바깥 조인이
         * 생기는 `find`와 `refresh`도 오류가 난다. 그때는 먼저 읽고 `em.lock`으로 잠근다.
         *
         * `union`으로 합친 조회는 여기서도 걸러지지 않아, 잠금을 걸어도 오류 없이 잠기지 않는다.
         */
        override fun determineLockingStrategy(
            querySpec: QuerySpec,
            forUpdateClause: ForUpdateClause,
            followOnLocking: Boolean?,
        ): LockStrategy = super.determineLockingStrategy(querySpec, forUpdateClause, false)
    }

    private companion object {
        const val READ_LOCK = " for key share"
    }
}
