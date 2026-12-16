package com.pawbridge.backend.store.internal.infrastructure

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.postgresql.util.PSQLException
import org.postgresql.util.ServerErrorMessage
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.transaction.TransactionSystemException
import java.sql.BatchUpdateException
import java.sql.SQLException
import java.util.stream.Stream

class StoreRollbackCharsetTranslatorTest {
    private val translator = StoreRollbackCharsetTranslator()

    @Test
    fun `커밋 실패에 상점 문자셋 제약 위반이 감싸였을 때__변환하면__지원하지 않는 문자 400 업무 오류가 된다`() {
        // given
        val failure = TransactionSystemException(
            "synthetic private commit text",
            error("23514", "pawbridge_store", "ck_rollback_charset_orders"),
        )

        // when
        val translated = translator.translate(failure)

        // then
        assertNotNull(translated)
        assertEquals(400, translated!!.status)
        assertEquals("UNSUPPORTED_CHARACTERS", translated.errorCode)
        assertEquals("일부 이모지 등 지원하지 않는 문자를 제외해 주세요.", translated.message)
        assertSame(failure, translated.cause)
    }

    @Test
    fun `제약 정보가 JDBC 다음 예외에 있을 때__변환하면__배치 안의 위반도 알아본다`() {
        // given
        val batch = BatchUpdateException("synthetic private batch text", "23514", IntArray(0))
        batch.nextException = error("23514", "pawbridge_store", "ck_rollback_charset_products")

        // when
        val translated = translator.translate(DataIntegrityViolationException("synthetic private SQL", batch))

        // then
        assertEquals("UNSUPPORTED_CHARACTERS", translated?.errorCode)
    }

    @ParameterizedTest
    @MethodSource("otherFailures")
    fun `다른 상태나 다른 스키마나 다른 제약이나 구조 없는 실패일 때__변환하면__바꾸지 않는다`(failure: RuntimeException) {
        // given
        // when
        val translated = translator.translate(failure)

        // then
        assertNull(translated)
    }

    companion object {
        @JvmStatic
        fun otherFailures(): Stream<RuntimeException> = Stream.of(
            DataIntegrityViolationException("synthetic", error("23505", "pawbridge_store", "ck_rollback_charset_orders")),
            DataIntegrityViolationException("synthetic", error("23514", "pawbridge_user", "ck_rollback_charset_orders")),
            DataIntegrityViolationException("synthetic", error("23514", "pawbridge_store", "business_constraint")),
            DataIntegrityViolationException(
                "23514 pawbridge_store ck_rollback_charset_orders",
                SQLException("23514 pawbridge_store ck_rollback_charset_orders", "23514"),
            ),
            TransactionSystemException("synthetic private commit failure"),
        )

        private fun error(state: String, schema: String, constraint: String): PSQLException {
            return PSQLException(
                ServerErrorMessage(
                    "SERROR\u0000C" + state + "\u0000Msynthetic-private\u0000s" + schema + "\u0000n" + constraint + "\u0000",
                ),
            )
        }
    }
}
