package com.pawbridge.backend

import com.ninjasquad.springmockk.MockkBean
import com.pawbridge.backend.boot.configuration.ReadSecurityConfiguration
import com.pawbridge.backend.boot.web.CommonExceptionHandler
import com.pawbridge.backend.community.internal.note.application.DeletePrivateNote
import com.pawbridge.backend.community.internal.note.application.NoteDeletion
import com.pawbridge.backend.community.internal.note.web.NoteDeletionController
import com.pawbridge.backend.user.api.ContactMember
import com.pawbridge.backend.user.api.ContactMemberQuery
import com.pawbridge.backend.user.api.ContactMemberUnavailableException
import com.pawbridge.backend.user.internal.statistics.application.TotalUserCountQuery
import com.pawbridge.backend.user.internal.statistics.web.TotalUserCountController
import io.jsonwebtoken.Jwts
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.hamcrest.Matchers
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.context.ContextConfiguration
import org.springframework.test.json.JsonCompareMode
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.TransactionSystemException
import java.time.Clock
import java.util.UUID
import java.util.stream.Stream

/** Real MVC/JWT and current-member callback; the mocked port proves no SQL, commit, FK or SSE behavior. */
@WebMvcTest(
    controllers = [NoteDeletionController::class],
    excludeAutoConfiguration = [UserDetailsServiceAutoConfiguration::class],
)
@ContextConfiguration(
    classes = [
        NoteDeletionController::class,
        DeletePrivateNote::class,
        TotalUserCountController::class,
        ReadSecurityConfiguration::class,
        F3TestInputs.SecurityInputs::class,
        CommonExceptionHandler::class,
    ],
)
class NoteDeletionHttpTest {
    @Autowired
    lateinit var mvc: MockMvc

    @MockkBean
    lateinit var members: ContactMemberQuery

    @MockkBean
    lateinit var mutation: NoteDeletion

    @MockkBean(name = "readClock")
    lateinit var clock: Clock

    @MockkBean
    lateinit var counts: TotalUserCountQuery

    @ParameterizedTest
    @ValueSource(strings = ["USER", "EXPIRYLESS_ADMIN"])
    fun `서명된 사용자나 만료 없는 관리자 토큰일 때__위조 헤더로 삭제하면__검증된 호출자만 쓰고 빈 200을 준다`(
        tokenKind: String,
    ) {
        // given
        // Expiry remains optional for general REST; exact stream keeps its separate expiry requirement.
        val token = if (tokenKind == "USER") {
            F3TestInputs.token(7, "ROLE_USER")
        } else {
            Jwts.builder().claim("userId", 7L).claim("role", "ROLE_ADMIN").signWith(F3TestInputs.KEY).compact()
        }

        every { members.get(any()) } returns active()
        every { mutation.delete(any(), any(), any(), any()) } answers {
            thirdArg<Runnable>().run()
        }

        // when
        val result = mvc.perform(
            delete(PATH)
                .header("Authorization", "Bearer $token")
                .header("X-User-Id", "999")
                .header("X-User-Role", "ROLE_ADMIN")
                .header("X-Auth-Expires-At", Long.MAX_VALUE),
        )

        // then
        result
            .andExpect(status().isOk())
            .andExpect(content().string(""))
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(header().doesNotExist("Set-Cookie"))
        verify(exactly = 1) { mutation.delete(7L, NOTE, any(), any()) }
        verify(exactly = 1) { members.get(7) }
        confirmVerified(mutation, members, clock, counts)
        cleared()
    }

    @ParameterizedTest
    @MethodSource("failures")
    fun `현재 회원이나 삭제 포트가 실패했을 때__삭제하면__비활성 없음 회원 저장소 쓰기 정책을 유지한다`(
        kind: String,
        status: Int,
        errorCode: String,
        message: String,
    ) {
        // given
        val failure: RuntimeException? = when (kind) {
            "inactive" -> null
            "missing" -> NoteDeletion.MissingOwnedNote()
            "member" -> ContactMemberUnavailableException(IllegalStateException("private-member"))
            "DAO" -> DataAccessResourceFailureException("private-SQL-body")
            else -> TransactionSystemException("private-commit-detail")
        }
        if (kind == "member") {
            every { members.get(any()) } throws failure!!
        } else {
            every { members.get(any()) } returns if (kind == "inactive") ContactMember(7L, "", false, true) else active()
        }

        every { mutation.delete(any(), any(), any(), any()) } answers {
            thirdArg<Runnable>().run()
            if (failure != null) {
                throw failure
            }
        }

        // when
        val result = mvc.perform(delete(PATH).header("Authorization", "Bearer " + F3TestInputs.token(7, "ROLE_USER")))

        // then
        result
            .andExpect(status().`is`(status))
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(header().doesNotExist("Set-Cookie"))
            .andExpect(content().json(errorBody(status, errorCode, message), JsonCompareMode.STRICT))
        verify(exactly = 1) { mutation.delete(7L, NOTE, any(), any()) }
        verify(exactly = 1) { members.get(7) }
        confirmVerified(mutation, members, clock, counts)
        cleared()
    }

    private fun noDependencies() {
        confirmVerified(members, mutation, clock, counts)
        cleared()
    }

    companion object {
        private val NOTE: UUID = UUID.fromString("f2800000-0000-0000-0000-000000000001")
        private val PATH = "/api/v1/notes/" + NOTE
        private const val ADMIN_COUNT = "/api/v1/admin/users/stats/total-users"

        @JvmStatic
        fun failures(): Stream<Arguments> {
            return Stream.of(
                Arguments.of("inactive", 403, "MEMBER_INACTIVE", "이용할 수 없는 회원입니다."),
                Arguments.of("missing", 404, "NOTE_NOT_FOUND", "쪽지를 찾을 수 없습니다."),
                Arguments.of("member", 500, "INTERNAL_SERVER_ERROR", "서버 내부 오류가 발생했습니다."),
                Arguments.of("DAO", 500, "INTERNAL_SERVER_ERROR", "서버 내부 오류가 발생했습니다."),
                Arguments.of("TX", 500, "INTERNAL_SERVER_ERROR", "서버 내부 오류가 발생했습니다."),
            )
        }

        private fun active(): ContactMember = ContactMember(7L, " 原文 ", true, false)

        private fun cleared() {
            assertThat(SecurityContextHolder.getContext().authentication).isNull()
        }
    }
}
