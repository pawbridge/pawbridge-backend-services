package com.pawbridge.backend.animal.internal.command.infrastructure.persistence

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.postgresql.util.PSQLException
import org.postgresql.util.ServerErrorMessage
import org.springframework.dao.DataIntegrityViolationException
import java.sql.BatchUpdateException

class RollbackCharsetTranslatorTest {
    private val translator = RollbackCharsetTranslator()

    private fun error(schema: String, constraint: String, state: String): PSQLException {
        return PSQLException(
            ServerErrorMessage("SERROR\u0000C" + state + "\u0000Mconstraint violation\u0000s" + schema + "\u0000n" + constraint + "\u0000\u0000"),
        )
    }

    @Test
    fun `롤백 문자셋 제약 위반이 DB 예외로 감싸졌을 때__변환하면__400 업무 오류와 원래 안내 문구가 된다`() {
        // given
        val failure = DataIntegrityViolationException(
            "check",
            error("pawbridge_animal", "ck_rollback_charset_animals", "23514"),
        )

        // when
        val translated = translator.translate(failure)

        // then
        assertThat(translated).isInstanceOf(RollbackCharsetViolationException::class.java)
        assertThat(translated!!.status).isEqualTo(400)
        assertThat(translated.message).isEqualTo(PostgresqlRollbackCharsetViolation.MESSAGE)
    }

    @Test
    fun `문자셋 제약 위반이 커밋 예외와 배치 다음 예외로 감싸졌을 때__변환하면__400 업무 오류가 된다`() {
        // given
        val batch = BatchUpdateException()
        batch.nextException = error("pawbridge_animal", "ck_rollback_charset_shelters", "23514")

        // when
        val translated = translator.translate(RuntimeException("commit", batch))

        // then
        assertThat(translated).isInstanceOf(RollbackCharsetViolationException::class.java)
    }

    @ParameterizedTest
    @ValueSource(strings = ["foreign-schema", "foreign-constraint", "foreign-state"])
    fun `스키마나 제약이나 상태가 관련 없는 DB 오류일 때__변환하면__바꾸지 않아 500으로 남는다`(kind: String) {
        // given
        val failure = error(
            if (kind == "foreign-schema") "public" else "pawbridge_animal",
            if (kind == "foreign-constraint") "fk_animal_chat" else "ck_rollback_charset_animals",
            if (kind == "foreign-state") "23503" else "23514",
        )

        // when
        val database = translator.translate(DataIntegrityViolationException("db", failure))
        val commit = translator.translate(RuntimeException("commit", failure))

        // then
        assertThat(database).isNull()
        assertThat(commit).isNull()
    }
}
