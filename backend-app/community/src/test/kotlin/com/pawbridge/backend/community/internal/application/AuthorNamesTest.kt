package com.pawbridge.backend.community.internal.application

import com.pawbridge.backend.community.support.contactMemberQuery
import com.pawbridge.backend.community.support.userNicknameQuery
import com.pawbridge.backend.user.api.ContactMember
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class AuthorNamesTest {
    @Test
    fun `이름이 있거나 비었거나 없는 회원일 때__작성자 이름을 찾으면__없는 회원만 탈퇴한 회원이고 빈 이름은 null이다`() {
        // given
        val users = userNicknameQuery { mapOf(7L to "초코맘", 8L to "", 9L to "  \t ") }

        // when
        val names = users.authorNames(listOf(7L, 8L, 9L, 10L))
        val nameless = users.authorName(8L)
        val withdrawn = users.authorName(10L)

        // then
        assertThat(names).isEqualTo(mapOf(7L to "초코맘", 8L to null, 9L to "  \t ", 10L to "탈퇴한 회원"))
        assertThat(nameless).isNull()
        assertThat(withdrawn).isEqualTo("탈퇴한 회원")
    }

    @Test
    fun `한 사람이 여러 개를 썼을 때__작성자 이름을 찾으면__중복 없이 한 번만 묻는다`() {
        // given
        val asked = ArrayList<Collection<Long>>()
        val users = userNicknameQuery { ids ->
            asked.add(ids)
            mapOf(7L to "초코맘", 12L to "보리아빠")
        }

        // when
        users.authorNames(listOf(7L, 12L, 7L))

        // then
        assertThat(asked).containsExactly(listOf(7L, 12L))
    }

    @Test
    fun `작성자가 없을 때__작성자 이름을 찾으면__회원 모듈에 묻지 않는다`() {
        // given
        val users = userNicknameQuery { throw AssertionError("No nickname read") }

        // when
        val names = users.authorNames(listOf())

        // then
        assertThat(names).isEmpty()
    }

    @Test
    fun `이름을 읽지 못할 때__작성자 이름을 찾으면__기본 이름으로 가리지 않고 같은 예외를 던진다`() {
        // given
        val failure = IllegalStateException("synthetic")
        val users = userNicknameQuery { throw failure }

        // when
        val thrown = catchThrowable { users.authorNames(listOf(7L)) }

        // then
        assertThat(thrown).isSameAs(failure)
    }

    @Test
    fun `활동 중인 회원일 때__새로 쓸 이름을 찾으면__이름을 주고 빈 이름은 null이다`() {
        // given
        val members = contactMemberQuery { id -> ContactMember(id, if (id == 7L) "초코맘" else "", true, false) }

        // when
        val name = members.activeAuthorName(7L)
        val nameless = members.activeAuthorName(8L)

        // then
        assertThat(name).isEqualTo("초코맘")
        assertThat(nameless).isNull()
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `탈퇴했거나 탈퇴 처리 중인 회원일 때__새로 쓸 이름을 찾으면__403으로 거부한다`(deletionPending: Boolean) {
        // given
        val members = contactMemberQuery { id -> ContactMember(id, "탈퇴한 회원", false, deletionPending) }

        // when
        val failure = catchThrowable { members.activeAuthorName(7L) }

        // then
        assertThat(failure).isInstanceOfSatisfying(MemberInactiveException::class.java) {
            assertThat(it.status).isEqualTo(403)
            assertThat(it.errorCode).isEqualTo("MEMBER_INACTIVE")
        }
    }
}
