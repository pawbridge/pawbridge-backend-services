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

// 실제 제약 이름과 어느 쓰기에서 걸리는지는 StoreCatalogWriteJpaContractTest가 진짜 DB로 확인한다.
// 여기서는 응답 모양과, 바꾸면 안 되는 실패를 그대로 두는지만 본다.
class StoreConstraintConflictTranslatorTest {
    private val translator = StoreConstraintConflictTranslator()

    @Test
    fun `커밋 실패에 상점 카테고리 이름 고유 제약 위반이 감싸였을 때__변환하면__원인을 담은 409 업무 오류가 된다`() {
        // given
        val failure = TransactionSystemException(
            "synthetic private commit text",
            error("23505", "pawbridge_store", "categories", "ukt8o6pivur7nn124jehx7cygw5"),
        )

        // when
        val translated = translator.translate(failure)

        // then
        assertNotNull(translated)
        assertEquals(409, translated!!.status)
        assertEquals("CATEGORY_NAME_ALREADY_EXISTS", translated.errorCode)
        assertSame(failure, translated.cause)
    }

    @Test
    fun `제약 정보가 JDBC 다음 예외에 있을 때__변환하면__배치 안의 위반도 알아본다`() {
        // given
        val batch = BatchUpdateException("synthetic private batch text", "23505", IntArray(0))
        batch.nextException = error("23505", "pawbridge_store", "product_skus", "uk7j7kyn1tsyb9xlluxn1x62us0")

        // when
        val translated = translator.translate(DataIntegrityViolationException("synthetic private SQL", batch))

        // then
        assertEquals("SKU_CODE_ALREADY_EXISTS", translated?.errorCode)
    }

    @ParameterizedTest
    @MethodSource("otherFailures")
    fun `다른 상태나 다른 스키마나 모르는 제약이나 카테고리 외래 키나 구조 없는 실패일 때__변환하면__바꾸지 않는다`(failure: RuntimeException) {
        // given
        // when
        val translated = translator.translate(failure)

        // then
        assertNull(translated)
    }

    companion object {
        @JvmStatic
        fun otherFailures(): Stream<RuntimeException> = Stream.of(
            DataIntegrityViolationException("synthetic", error("23514", "pawbridge_store", "categories", "ukt8o6pivur7nn124jehx7cygw5")),
            DataIntegrityViolationException("synthetic", error("23505", "pawbridge_user", "categories", "ukt8o6pivur7nn124jehx7cygw5")),
            DataIntegrityViolationException("synthetic", error("23505", "pawbridge_store", "orders", "orders_pkey")),
            // 카테고리 외래 키 위반은 삭제 쪽과 상품 저장 쪽이 표 이름과 제약 이름까지 같아 가를 수 없다.
            // 그래서 여기서는 바꾸지 않고, 카테고리 삭제 경로가 자기 트랜잭션 안에서 직접 409로 바꾼다.
            DataIntegrityViolationException("synthetic", error("23503", "pawbridge_store", "products", "fkog2rp4qthbtt2lfyhfo32lsw9")),
            DataIntegrityViolationException(
                "23505 pawbridge_store ukt8o6pivur7nn124jehx7cygw5",
                SQLException("23505 pawbridge_store ukt8o6pivur7nn124jehx7cygw5", "23505"),
            ),
            TransactionSystemException("synthetic private commit failure"),
        )

        private fun error(state: String, schema: String, table: String, constraint: String): PSQLException {
            return PSQLException(
                ServerErrorMessage(
                    "SERROR\u0000C" + state + "\u0000Msynthetic-private\u0000s" + schema + "\u0000t" + table +
                        "\u0000n" + constraint + "\u0000",
                ),
            )
        }
    }
}
