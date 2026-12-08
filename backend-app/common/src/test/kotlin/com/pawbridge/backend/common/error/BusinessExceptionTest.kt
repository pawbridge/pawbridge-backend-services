package com.pawbridge.backend.common.error

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class BusinessExceptionTest {
    private class Failure(status: Int, errorCode: String) : BusinessException(status, errorCode, "실패했습니다.")

    @ParameterizedTest
    @ValueSource(ints = [400, 404, 409, 503, 599])
    fun `오류 상태 코드일 때__만들면__상태와 코드와 문구를 그대로 가진다`(status: Int) {
        // given, when
        val failure = Failure(status, "SAMPLE_FAILED")

        // then
        assertEquals(status, failure.status)
        assertEquals("SAMPLE_FAILED", failure.errorCode)
        assertEquals("실패했습니다.", failure.message)
    }

    @ParameterizedTest
    @ValueSource(ints = [200, 302, 399, 600])
    fun `오류가 아닌 상태 코드일 때__만들면__거절한다`(status: Int) {
        assertThrows(IllegalArgumentException::class.java) { Failure(status, "SAMPLE_FAILED") }
    }

    @Test
    fun `오류 코드가 비었을 때__만들면__거절한다`() {
        assertThrows(IllegalArgumentException::class.java) { Failure(404, " ") }
    }
}
