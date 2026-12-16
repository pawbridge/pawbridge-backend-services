package com.pawbridge.backend.community.internal.chat.infrastructure

import com.pawbridge.backend.user.api.ContactMemberQuery
import com.pawbridge.backend.user.api.ContactMemberUnavailableException
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.Test
import java.time.Clock

class JdbcMemberChatMemberLookupTest {
    @Test
    fun `회원 조회가 실패했을 때__활성 회원을 확인하면__업무 거절로 바꾸지 않고 조회 실패를 그대로 올린다`() {
        // given
        val users = mockk<ContactMemberQuery>()
        val failure = ContactMemberUnavailableException(IllegalStateException("synthetic-private-member"))
        every { users.get(7) } throws failure
        val chat = JdbcMemberChat(mockk(), mockk(), users, mockk(), Clock.systemUTC(), mockk())

        // when
        val thrown = catchThrowable { chat.active(7) }

        // then
        assertThat(thrown).isSameAs(failure)
    }
}
