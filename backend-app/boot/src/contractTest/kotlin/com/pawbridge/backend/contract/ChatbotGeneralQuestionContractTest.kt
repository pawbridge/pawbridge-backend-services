package com.pawbridge.backend.contract

import com.pawbridge.backend.animal.internal.chatbot.infrastructure.repository.JdbcChatbotRetention
import com.pawbridge.backend.boot.configuration.ChatbotRetentionConfiguration.ChatbotRetentionJob
import java.time.Clock
import java.time.LocalDateTime
import java.time.ZoneId
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.support.TransactionTemplate

/**
 * 메인 화면처럼 공고 없이 묻는 포우 AI의 기록(animal V13)을 실제 PostgreSQL과 앱 역할로 확인한다.
 * 공고 없는 대화와 차단 기록은 animal_id를 비워 남기고, 1년 보관 정리는 공고 유무와 관계없이 지운다.
 */
class ChatbotGeneralQuestionContractTest : ContractTestBase() {
    @Autowired
    @Qualifier("writeJdbc")
    private lateinit var jdbc: JdbcTemplate

    @Autowired
    @Qualifier("writeTransaction")
    private lateinit var transaction: TransactionTemplate

    private val admin get() = ContractPostgres.admin

    @AfterEach
    fun removeRows() {
        admin.update(
            "DELETE FROM pawbridge_animal.chatbot_messages WHERE session_id IN " +
                "(SELECT id FROM pawbridge_animal.chatbot_sessions WHERE anonymous_session_id LIKE 'g-anon-%')",
        )
        admin.update("DELETE FROM pawbridge_animal.chatbot_sessions WHERE anonymous_session_id LIKE 'g-anon-%'")
        admin.update("DELETE FROM pawbridge_animal.chatbot_block_logs WHERE anonymous_session_id LIKE 'g-anon-%'")
    }

    @Test
    fun `V13을 적용했을 때__animal_id 칸을 보면__두 표 모두 비워 둘 수 있고 동물 외래 키는 그대로다`() {
        // when
        val nullable = admin.queryForList(
            "SELECT table_name || ':' || is_nullable FROM information_schema.columns " +
                "WHERE table_schema = 'pawbridge_animal' AND column_name = 'animal_id' " +
                "AND table_name IN ('chatbot_sessions', 'chatbot_block_logs') ORDER BY table_name",
            String::class.java,
        )
        val foreignKeys = admin.queryForObject(
            "SELECT count(*) FROM pg_constraint WHERE conname = 'fk_chatbot_sessions_animal' AND contype = 'f'",
            Long::class.java,
        )

        // then
        assertThat(nullable).containsExactly("chatbot_block_logs:YES", "chatbot_sessions:YES")
        assertThat(foreignKeys).isEqualTo(1L)
    }

    @Test
    fun `공고 없는 대화와 차단 기록을 앱 역할로 저장할 때__animal_id 없이 남는다`() {
        // when
        seedSession(jdbc, "g-new", RECENT)
        jdbc.update(
            "INSERT INTO pawbridge_animal.chatbot_messages(session_id, role, content, created_at) VALUES ('g-new', 'USER', '합성 질문', now())",
        )
        seedBlockLog(jdbc, RECENT)

        // then
        assertThat(
            admin.queryForObject(
                "SELECT count(*) FROM pawbridge_animal.chatbot_sessions WHERE id = 'g-new' AND animal_id IS NULL",
                Long::class.java,
            ),
        ).isEqualTo(1L)
        assertThat(
            admin.queryForObject(
                "SELECT count(*) FROM pawbridge_animal.chatbot_block_logs WHERE anonymous_session_id = 'g-anon-block' AND animal_id IS NULL",
                Long::class.java,
            ),
        ).isEqualTo(1L)
    }

    @Test
    fun `1년이 지난 공고 없는 기록일 때__정리하면__최근 기록만 남긴다`() {
        // given
        seedSession(admin, "g-old", OLD)
        admin.update(
            "INSERT INTO pawbridge_animal.chatbot_messages(session_id, role, content, created_at) VALUES ('g-old', 'USER', '합성 질문', ?::timestamp)",
            OLD,
        )
        seedSession(admin, "g-recent", RECENT)
        seedBlockLog(admin, OLD)
        seedBlockLog(admin, RECENT)

        // when
        val clock = Clock.fixed(LocalDateTime.parse(NOW).atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault())
        ChatbotRetentionJob(JdbcChatbotRetention(jdbc), transaction, clock).deleteExpired()

        // then
        assertThat(
            admin.queryForList(
                "SELECT id FROM pawbridge_animal.chatbot_sessions WHERE anonymous_session_id LIKE 'g-anon-%'",
                String::class.java,
            ),
        ).containsExactly("g-recent")
        assertThat(
            admin.queryForObject(
                "SELECT count(*) FROM pawbridge_animal.chatbot_block_logs WHERE anonymous_session_id = 'g-anon-block'",
                Long::class.java,
            ),
        ).isEqualTo(1L)
    }

    private fun seedSession(target: JdbcTemplate, id: String, createdAt: String) {
        target.update(
            "INSERT INTO pawbridge_animal.chatbot_sessions(id, anonymous_session_id, animal_id, created_at) VALUES (?, ?, NULL, ?::timestamp)",
            id, "g-anon-$id", createdAt,
        )
    }

    private fun seedBlockLog(target: JdbcTemplate, createdAt: String) {
        target.update(
            "INSERT INTO pawbridge_animal.chatbot_block_logs(animal_id, anonymous_session_id, ip_hash, category, reason, " +
                "question_length, question_preview, created_at) VALUES (NULL, 'g-anon-block', ?, 'RATE_LIMIT', 'SESSION_MESSAGE_LIMIT', 4, '합성 질문', ?::timestamp)",
            "0".repeat(64), createdAt,
        )
    }

    private companion object {
        const val NOW = "2027-12-01T00:00:00"
        const val OLD = "2026-11-30T23:59:59"
        const val RECENT = "2026-12-01T00:00:01"
    }
}
