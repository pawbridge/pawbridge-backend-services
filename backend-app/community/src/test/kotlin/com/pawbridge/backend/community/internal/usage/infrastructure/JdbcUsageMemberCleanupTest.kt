package com.pawbridge.backend.community.internal.usage.infrastructure

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.jdbc.core.JdbcOperations

class JdbcUsageMemberCleanupTest {
    @ParameterizedTest
    @CsvSource("true, 3", "false, 0")
    fun `이용 기록 테이블을 만들기 전이거나 만든 뒤일 때__회원 번호를 지우면__테이블이 있을 때만 고쳐 회원 삭제를 막지 않는다`(installed: Boolean, cleared: Int) {
        // given
        val jdbc = mockk<JdbcOperations>()
        every { jdbc.queryForObject(any<String>(), Boolean::class.javaObjectType) } returns installed
        every { jdbc.update(any<String>(), 7L) } returns 3

        // when
        val result = JdbcUsageMemberCleanup(jdbc).forget(7)

        // then
        assertThat(result).isEqualTo(cleared)
        verify(exactly = if (installed) 1 else 0) { jdbc.update(any<String>(), 7L) }
    }
}
