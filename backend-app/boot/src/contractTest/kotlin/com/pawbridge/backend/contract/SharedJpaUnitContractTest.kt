package com.pawbridge.backend.contract

import com.pawbridge.backend.boot.persistence.SharedJpaUnit
import com.querydsl.core.types.dsl.Expressions
import com.querydsl.core.types.dsl.PathBuilder
import com.querydsl.jpa.impl.JPAQueryFactory
import jakarta.persistence.Entity
import jakarta.persistence.EntityManager
import jakarta.persistence.EntityManagerFactory
import jakarta.persistence.Id
import jakarta.persistence.LockModeType
import jakarta.persistence.Table
import java.time.Duration
import java.time.LocalDateTime
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.hibernate.LockOptions
import org.hibernate.Session
import org.hibernate.annotations.DynamicUpdate
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.orm.jpa.EntityManagerFactoryUtils
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean
import org.springframework.orm.jpa.SharedEntityManagerCreator
import org.springframework.transaction.support.TransactionTemplate

/**
 * 모듈들이 함께 쓸 JPA 설정([SharedJpaUnit])이 실제 PostgreSQL에서 지금의 JDBC 코드와 같은 약속을 지키는지 본다.
 * 옮긴 모듈의 엔티티가 바뀌어도 흔들리지 않게, 이미 있는 표에 시험용 엔티티를 붙여 확인한다.
 */
class SharedJpaUnitContractTest : UserRepositoryContractBase() {
    @Autowired
    @Qualifier("dataSource")
    private lateinit var source: DataSource

    private lateinit var unit: LocalContainerEntityManagerFactoryBean
    private lateinit var factory: EntityManagerFactory
    private lateinit var entities: EntityManager
    private lateinit var transaction: TransactionTemplate

    @BeforeEach
    fun openUnit() {
        unit = SharedJpaUnit.entityManagerFactory(
            source,
            ContractUser::class.java.name,
            ContractNoteMember::class.java.name,
            ContractPost::class.java.name,
            ContractPostSearchDocument::class.java.name,
        )
        unit.afterPropertiesSet()
        factory = unit.`object`!!
        entities = SharedEntityManagerCreator.createSharedEntityManager(factory)
        transaction = TransactionTemplate(SharedJpaUnit.transactionManager(factory))
    }

    @AfterEach
    fun closeUnit() {
        unit.destroy()
    }

    enum class LockPath { QUERYDSL, FIND, LOCK, NATIVE_ALIAS }

    @ParameterizedTest
    @EnumSource(LockPath::class)
    fun `다른 연결이 회원을 참조 중일 때__쓰기 잠금을 걸면__참조가 끝날 때까지 기다린다`(path: LockPath) {
        // given
        insertUser(USER)

        // when
        val finished = finishesWhileAnotherHolds("FOR KEY SHARE") { lockUser(path, LockModeType.PESSIMISTIC_WRITE) }

        // then
        assertThat(finished).isFalse()
    }

    @ParameterizedTest
    @EnumSource(LockPath::class)
    fun `다른 연결이 회원의 일반 칸을 고치는 중일 때__읽기 잠금을 걸면__기다리지 않는다`(path: LockPath) {
        // given
        insertUser(USER)

        // when
        val finished = finishesWhileAnotherHolds("FOR NO KEY UPDATE") { lockUser(path, LockModeType.PESSIMISTIC_READ) }

        // then
        assertThat(finished).isTrue()
    }

    @ParameterizedTest
    @EnumSource(LockPath::class)
    fun `다른 연결이 회원을 지우려고 잠갔을 때__읽기 잠금을 걸면__그 잠금이 풀릴 때까지 기다린다`(path: LockPath) {
        // given
        insertUser(USER)

        // when
        val finished = finishesWhileAnotherHolds("FOR UPDATE") { lockUser(path, LockModeType.PESSIMISTIC_READ) }

        // then
        assertThat(finished).isFalse()
    }

    @Test
    fun `앞 순서의 행을 다른 연결이 잠갔을 때__잠긴 행을 건너뛰라고 하면__다음 행을 바로 준다`() {
        // given
        insertUser(USER)
        insertUser(OTHER)
        var picked: List<Long> = emptyList()

        // when
        val finished = finishesWhileAnotherHolds("FOR UPDATE") {
            picked = transaction.execute {
                queries().select(userId).from(user).where(userId.`in`(USER, OTHER)).orderBy(userId.asc()).limit(1)
                    .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                    .setHint("jakarta.persistence.lock.timeout", LockOptions.SKIP_LOCKED)
                    .fetch()
            }!!
        }

        // then
        assertThat(finished).isTrue()
        assertThat(picked).isEqualTo(listOf(OTHER))
    }

    @Test
    fun `다른 연결이 회원을 지우려고 잠갔을 때__기다리지 말라며 em lock으로 읽기 잠금을 걸면__바로 실패한다`() {
        // given
        insertUser(USER)
        var failure: Throwable? = null

        // when
        val finished = finishesWhileAnotherHolds("FOR UPDATE") {
            failure = catchThrowable {
                transaction.executeWithoutResult {
                    val found = entities.find(ContractUser::class.java, USER)
                    val noWait = mapOf("jakarta.persistence.lock.timeout" to LockOptions.NO_WAIT)
                    entities.lock(found, LockModeType.PESSIMISTIC_READ, noWait)
                }
            }
        }

        // then
        assertThat(finished).isTrue()
        assertThat(failure).hasStackTraceContaining("could not obtain lock on row")
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "select u.userId from ContractUser u left join ContractNoteMember m on m.memberId = u.userId",
            "select distinct u.userId from ContractUser u",
        ],
    )
    fun `잠금을 SQL에 붙일 수 없는 조회일 때__잠그라고 하면__잠그지 않고 넘어가는 대신 오류를 낸다`(query: String) {
        // given
        insertUser(USER)

        // when
        val failure = catchThrowable {
            transaction.executeWithoutResult {
                entities.createQuery(query, Long::class.javaObjectType).setLockMode(LockModeType.PESSIMISTIC_WRITE).resultList
            }
        }

        // then
        assertThat(failure).hasStackTraceContaining("is not supported")
    }

    @Test
    fun `바깥 조인이 있고 앞 순서의 행이 잠겼을 때__잠글 표를 별칭으로 정하면__그 표의 다음 행을 잠그고 준다`() {
        // given
        insertUser(USER)
        insertUser(OTHER)
        val member = PathBuilder(ContractNoteMember::class.java, "m")
        val memberId = member.getNumber("memberId", Long::class.javaObjectType)
        var picked: List<Long> = emptyList()
        var freeWhileLocked: List<Long> = emptyList()

        // when
        val finished = finishesWhileAnotherHolds("FOR UPDATE") {
            transaction.executeWithoutResult {
                picked = queries().select(userId).from(user).leftJoin(member).on(memberId.eq(userId))
                    .where(userId.`in`(USER, OTHER), memberId.isNull).orderBy(userId.asc()).limit(1)
                    .setHint("org.hibernate.lockMode.u", LockModeType.PESSIMISTIC_WRITE)
                    .setHint("jakarta.persistence.lock.timeout", LockOptions.SKIP_LOCKED)
                    .fetch()
                freeWhileLocked = ContractPostgres.admin.queryForList(
                    "SELECT user_id FROM pawbridge_user.users WHERE user_id IN ($USER, $OTHER) FOR UPDATE SKIP LOCKED",
                    Long::class.javaObjectType,
                )
            }
        }

        // then
        assertThat(finished).isTrue()
        assertThat(picked).isEqualTo(listOf(OTHER))
        assertThat(freeWhileLocked).`as`("두 행 모두 잠겨 있어 다른 연결이 잡을 행이 없다").isEmpty()
    }

    @Test
    fun `읽기 전용 트랜잭션일 때__쓰면__PostgreSQL이 거부하고 값은 그대로이다`() {
        // given
        insertUser(USER, nickname = "처음")
        transaction.isReadOnly = true

        // when
        val failure = catchThrowable { transaction.executeWithoutResult { rename("바뀜") } }

        // then
        assertThat(failure).hasStackTraceContaining("read-only transaction")
        assertThat(userRow(USER).get("nickname").asText()).isEqualTo("처음")
    }

    @Test
    fun `제한 시간을 따로 정하지 않았을 때__트랜잭션을 열면__15초 제한이 Hibernate까지 전해진다`() {
        // given
        // when
        val limit = transaction.execute {
            EntityManagerFactoryUtils.getTransactionalEntityManager(factory)!!.unwrap(Session::class.java).transaction.timeout
        }

        // then
        assertThat(limit).isBetween(1, 15)
    }

    // 시작한 지 1밀리초 안에 쿼리가 나가야 드러나는 오차라서 여러 번 잰다.
    @RepeatedTest(5)
    fun `1초 제한일 때__바로 잠긴 행을 기다리면__2초로 늘어나지 않고 1초에 끊긴다`() {
        // given
        insertUser(USER)
        transaction.timeout = 1
        var failure: Throwable? = null
        var waited = Duration.ZERO

        // when
        finishesWhileAnotherHolds("FOR UPDATE", patience = 4_000) {
            val start = System.nanoTime()
            failure = catchThrowable { lockUser(LockPath.QUERYDSL, LockModeType.PESSIMISTIC_WRITE) }
            waited = Duration.ofNanos(System.nanoTime() - start)
        }

        // then
        assertThat(failure).hasStackTraceContaining("canceling statement due to user request")
        assertThat(waited).isBetween(Duration.ofMillis(900), Duration.ofMillis(1_800))
    }

    @ParameterizedTest
    @EnumSource(LockPath::class, names = ["QUERYDSL", "FIND"])
    fun `1초 제한 중 0_6초를 이미 썼을 때__잠긴 행을 기다리면__제한이 풀리지 않고 곧 끊긴다`(path: LockPath) {
        // given
        insertUser(USER)
        transaction.timeout = 1
        var failure: Throwable? = null
        var waited = Duration.ZERO

        // when
        finishesWhileAnotherHolds("FOR UPDATE", patience = 4_000) {
            val start = System.nanoTime()
            failure = catchThrowable { lockUser(path, LockModeType.PESSIMISTIC_WRITE) { Thread.sleep(600) } }
            waited = Duration.ofNanos(System.nanoTime() - start)
        }

        // then
        assertThat(failure).hasStackTraceContaining("canceling statement due to user request")
        assertThat(waited).isLessThan(Duration.ofSeconds(4))
    }

    @Test
    fun `트랜잭션 밖일 때__오래 걸리는 조회를 하면__5초에 끊긴다`() {
        // given
        val start = System.nanoTime()

        // when
        val failure = catchThrowable { entities.createNativeQuery("SELECT 1 FROM pg_sleep(9)").resultList }

        // then
        val waited = Duration.ofNanos(System.nanoTime() - start)
        assertThat(failure).hasStackTraceContaining("canceling statement due to user request")
        assertThat(waited).isBetween(Duration.ofSeconds(4), Duration.ofSeconds(7))
    }

    @Test
    fun `한 트랜잭션에서 JDBC와 JPA로 함께 썼을 때__롤백하면__둘 다 남지 않는다`() {
        // given
        insertUser(USER, nickname = "처음")

        // when
        transaction.executeWithoutResult { status ->
            write.update("INSERT INTO pawbridge_community.private_note_members(member_id) VALUES (?)", USER)
            rename("바뀜")
            assertThat(noteMembers()).`as`("JPA는 같은 연결에서 JDBC가 막 쓴 행을 본다").isEqualTo(1)
            status.setRollbackOnly()
        }

        // then
        assertThat(userRow(USER).get("nickname").asText()).isEqualTo("처음")
        assertThat(count("SELECT count(*) FROM pawbridge_community.private_note_members WHERE member_id = ?", USER)).isZero()
    }

    @Test
    fun `같은 행이 이미 있을 때__없으면 넣기를 하면__오류 없이 0건이다`() {
        // given
        val insert = "insert into ContractNoteMember (memberId) values (:id) on conflict do nothing"

        // when
        val inserted = transaction.execute {
            (1..2).map { entities.createQuery(insert).setParameter("id", USER).executeUpdate() }
        }

        // then
        assertThat(inserted).isEqualTo(listOf(1, 0))
    }

    @Test
    fun `글 검색 문서가 이미 있을 때__없으면 넣고 있으면 고치기를 하면__지금 SQL과 같은 검색어가 저장된다`() {
        // given
        seedPost(POST, USER)

        // when
        transaction.executeWithoutResult {
            saveSearchDocument(title = "강아지", content = "산책 공원")
            saveSearchDocument(title = "고양이 집사", content = "모래 화장실")
        }

        // then
        val expected = scalar(
            "SELECT (setweight(to_tsvector('simple','고양이 집사'),'A') || setweight(to_tsvector('simple','모래 화장실'),'B'))::text",
        )
        assertThat(count("SELECT count(*) FROM pawbridge_community.post_search_documents WHERE post_id = ?", POST)).isEqualTo(1)
        assertThat(scalar("SELECT tokens::text FROM pawbridge_community.post_search_documents WHERE post_id = ?", POST)).isEqualTo(expected)
    }

    @Test
    fun `검색 문서가 여러 개일 때__QueryDSL로 검색하면__맞는 글만 지금 SQL과 같은 점수로 준다`() {
        // given
        seedPost(POST, USER)
        seedPost(POST + 1, USER)
        seedPost(POST + 2, USER)
        val insert = "INSERT INTO pawbridge_community.post_search_documents(post_id,title_hash,content_hash,analyzer_version,tokens) " +
            "VALUES (?, '', '', 'v', setweight(to_tsvector('simple',?),'A') || setweight(to_tsvector('simple',?),'B'))"
        execute(insert, POST, "공원", "강아지 산책")
        execute(insert, POST + 1, "강아지", "공원")
        execute(insert, POST + 2, "고양이", "집")
        val document = PathBuilder(ContractPostSearchDocument::class.java, "d")
        val postId = document.getNumber("postId", Long::class.javaObjectType)
        val tokens = document.getString("tokens")
        val anyWord = Expressions.stringTemplate("simple_tsquery({0})", "강아지 | 새")
        val allWords = Expressions.stringTemplate("simple_plain_tsquery({0})", "강아지 공원")
        val score = Expressions.numberTemplate(Double::class.javaObjectType, "ts_rank({0}, {1})", tokens, anyWord)
        val coverScore = Expressions.numberTemplate(Double::class.javaObjectType, "ts_rank_cd({0}, {1}, 32)", tokens, allWords)

        // when
        val found = queries().select(postId, score, coverScore).from(document)
            .where(
                Expressions.booleanTemplate("tsvector_matches({0}, {1})", tokens, anyWord),
                Expressions.booleanTemplate("tsvector_matches({0}, {1})", tokens, allWords),
            )
            .orderBy(score.desc())
            .fetch()
            .map { "${it.get(postId)} ${it.get(score)} ${it.get(coverScore)}" }

        // then
        val expected = ContractPostgres.admin.query(
            "SELECT post_id, ts_rank(tokens, to_tsquery('simple','강아지 | 새')) AS score, " +
                "ts_rank_cd(tokens, plainto_tsquery('simple','강아지 공원'), 32) AS cover " +
                "FROM pawbridge_community.post_search_documents WHERE post_id IN (?, ?) ORDER BY score DESC",
            { row, _ -> "${row.getLong(1)} ${row.getDouble(2)} ${row.getDouble(3)}" },
            POST, POST + 1,
        )
        assertThat(found).isEqualTo(expected)
        assertThat(found.first()).startsWith("${POST + 1} ")
    }

    @Test
    fun `트랜잭션 잠금 함수를 HQL로 불렀을 때__트랜잭션이 열려 있는 동안__다른 연결은 그 번호를 못 잡고 끝나면 잡는다`() {
        // given
        val tryExclusive = "SELECT pg_try_advisory_xact_lock(?, ?)::text"
        val tryShared = "SELECT pg_try_advisory_xact_lock_shared(?, ?)::text"
        val seen = ArrayList<String?>()

        // when
        transaction.executeWithoutResult {
            advisoryLock("advisory_xact_lock")
            seen.add(scalar(tryShared, LOCK_SPACE, LOCK_KEY))
        }
        transaction.executeWithoutResult {
            advisoryLock("advisory_xact_lock_shared")
            seen.add(scalar(tryShared, LOCK_SPACE, LOCK_KEY))
            seen.add(scalar(tryExclusive, LOCK_SPACE, LOCK_KEY))
        }
        seen.add(scalar(tryExclusive, LOCK_SPACE, LOCK_KEY))

        // then
        assertThat(seen).isEqualTo(listOf("false", "true", "false", "true"))
    }

    @Test
    @Tag("timezone-sensitive")
    fun `서버 시간대가 무엇이든__한국 시각을 저장하고 읽으면__시각이 그대로이다`() {
        // given
        seedPost(POST, USER, createdAt = "2026-03-01 00:30:00.123456")

        // when
        val read = transaction.execute {
            val found = entities.find(ContractPost::class.java, POST)
            found.updatedAt = LocalDateTime.of(2026, 3, 1, 8, 15, 30)
            found.createdAt
        }

        // then
        assertThat(read).isEqualTo(LocalDateTime.of(2026, 3, 1, 0, 30, 0, 123_456_000))
        assertThat(scalar("SELECT updated_at::text FROM pawbridge_community.posts WHERE post_id = ?", POST)).isEqualTo("2026-03-01 08:15:30")
    }

    // ---- 도우미 -------------------------------------------------------------------------------------------------

    private val user = PathBuilder(ContractUser::class.java, "u")
    private val userId = user.getNumber("userId", Long::class.javaObjectType)

    private fun queries() = JPAQueryFactory(entities)

    private fun rename(nickname: String) {
        entities.createQuery("update ContractUser set nickname = :nickname where userId = :id")
            .setParameter("nickname", nickname).setParameter("id", USER).executeUpdate()
    }

    private fun noteMembers(): Long =
        entities.createQuery("select count(*) from ContractNoteMember where memberId = :id", Long::class.javaObjectType)
            .setParameter("id", USER).singleResult

    private fun lockUser(path: LockPath, mode: LockModeType, before: () -> Unit = {}) {
        transaction.executeWithoutResult {
            before()
            when (path) {
                LockPath.QUERYDSL -> queries().selectFrom(user).where(userId.eq(USER)).setLockMode(mode).fetchOne()
                LockPath.FIND -> entities.find(ContractUser::class.java, USER, mode)
                LockPath.LOCK -> entities.lock(entities.find(ContractUser::class.java, USER), mode)
                LockPath.NATIVE_ALIAS ->
                    entities.createNativeQuery("SELECT u.user_id FROM pawbridge_user.users u WHERE u.user_id = $USER")
                        .setHint("org.hibernate.lockMode.u", mode)
                        .singleResult
            }
        }
    }

    private fun advisoryLock(function: String) {
        entities.createQuery("select $function(:space, :key)", String::class.java)
            .setParameter("space", LOCK_SPACE).setParameter("key", LOCK_KEY).singleResult
    }

    private fun saveSearchDocument(title: String, content: String) {
        entities.createQuery(
            "insert into ContractPostSearchDocument (postId, titleHash, contentHash, analyzerVersion, tokens) " +
                "values (:id, '', '', 'v', tsvector_concat(tsvector_weight(simple_tsvector(:title), 'A'), " +
                "tsvector_weight(simple_tsvector(:content), 'B'))) " +
                "on conflict (postId) do update set tokens = excluded.tokens",
        ).setParameter("id", POST).setParameter("title", title).setParameter("content", content).executeUpdate()
    }

    /** 다른 연결이 회원 행을 [held]로 잠근 동안 [action]이 끝났는지 돌려준다. 끝나지 않았으면 잠금을 푼 뒤 끝까지 기다린다. */
    private fun finishesWhileAnotherHolds(held: String, patience: Long = 700, action: () -> Unit): Boolean {
        val executor = Executors.newSingleThreadExecutor()
        try {
            return ContractPostgres.adminConnection { connection ->
                connection.autoCommit = false
                connection.createStatement().use {
                    it.execute("SELECT user_id FROM pawbridge_user.users WHERE user_id = $USER $held")
                }
                val pending = executor.submit(Callable { action() })
                val finished = try {
                    pending.get(patience, TimeUnit.MILLISECONDS)
                    true
                } catch (_: TimeoutException) {
                    false
                }
                connection.commit()
                pending.get(10, TimeUnit.SECONDS)
                finished
            }
        } finally {
            executor.shutdownNow()
        }
    }

    private companion object {
        const val USER = 7_910_001L
        const val OTHER = 7_910_002L
        const val POST = 7_910_101L
        const val LOCK_SPACE = 7_910
        const val LOCK_KEY = 20_261_230
    }
}

@Entity
@Table(schema = "pawbridge_user", name = "users")
class ContractUser(@Id var userId: Long, var nickname: String)

@Entity
@DynamicUpdate
@Table(schema = "pawbridge_community", name = "posts")
class ContractPost(@Id var postId: Long, var createdAt: LocalDateTime, var updatedAt: LocalDateTime)

@Entity
@Table(schema = "pawbridge_community", name = "private_note_members")
class ContractNoteMember(@Id var memberId: Long)

@Entity
@Table(schema = "pawbridge_community", name = "post_search_documents")
class ContractPostSearchDocument(
    @Id var postId: Long,
    var titleHash: String,
    var contentHash: String,
    var analyzerVersion: String,
    var tokens: String,
)
