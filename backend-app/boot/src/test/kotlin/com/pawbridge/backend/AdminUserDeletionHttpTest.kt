package com.pawbridge.backend

import com.ninjasquad.springmockk.MockkBean
import com.pawbridge.backend.boot.configuration.ReadSecurityConfiguration
import com.pawbridge.backend.boot.web.CommonExceptionHandler
import com.pawbridge.backend.user.internal.deletion.application.MemberCleanupUnavailableException
import com.pawbridge.backend.user.internal.deletion.application.UserDeletion
import com.pawbridge.backend.user.internal.deletion.web.AdminUserDeletionController
import com.pawbridge.backend.user.internal.profile.application.UserNotFoundException
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.justRun
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.http.MediaType
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.context.ContextConfiguration
import org.springframework.test.json.JsonCompareMode
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.sql.SQLException
import java.util.stream.Stream

@WebMvcTest(
    controllers = [AdminUserDeletionController::class],
    excludeAutoConfiguration = [UserDetailsServiceAutoConfiguration::class],
)
@ContextConfiguration(
    classes = [
        AdminUserDeletionController::class,
        ReadSecurityConfiguration::class,
        F3TestInputs.SecurityInputs::class,
        CommonExceptionHandler::class,
    ],
)
class AdminUserDeletionHttpTest {
    @Autowired
    lateinit var mvc: MockMvc

    @MockkBean
    lateinit var deletion: UserDeletion

    @Test
    fun `검증된 관리자와 위조 회원 헤더__삭제하면__바인딩된 대상만 쓰고 원래 봉투를 그대로 돌려준다`() {
        // given
        justRun { deletion.delete(any()) }

        // when
        val result = mvc.perform(
            delete(PATH + Long.MAX_VALUE)
                .header("Authorization", "Bearer " + F3TestInputs.token(7, "ROLE_ADMIN"))
                .header("X-User-Id", "8")
                .header("X-User-Role", "ROLE_USER")
                .param("userId", "8")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"userId\":8}"),
        )

        // then
        result
            .andExpect(status().isOk())
            .andExpect(header().doesNotExist("Set-Cookie"))
            .andExpect(
                content().json("{\"code\":200,\"message\":\"회원이 삭제되었습니다.\",\"data\":null}", JsonCompareMode.STRICT),
            )
        verify(exactly = 1) { deletion.delete(Long.MAX_VALUE) }
        confirmVerified(deletion)
        assertThat(SecurityContextHolder.getContext().authentication).isNull()
    }

    @ParameterizedTest
    @MethodSource("failures")
    fun `승인된 삭제 실패__범위 지정 어드바이스가 처리하면__내부 정보 없이 사용자 상태를 유지한다`(
        failure: RuntimeException,
        status: Int,
        errorCode: String,
        message: String,
    ) {
        // given
        every { deletion.delete(any()) } throws failure

        // when
        val result = mvc.perform(delete(PATH + 8).header("Authorization", "Bearer " + F3TestInputs.token(7, "ROLE_ADMIN")))

        // then
        result
            .andExpect(status().`is`(status))
            .andExpect(header().doesNotExist("Set-Cookie"))
            .andExpect(
                content().json(
                    "{\"code\":" + status + ",\"errorCode\":\"" + errorCode + "\",\"message\":\"" + message + "\",\"data\":null}",
                    JsonCompareMode.STRICT,
                ),
            )
        verify(exactly = 1) { deletion.delete(8) }
        confirmVerified(deletion)
        assertThat(SecurityContextHolder.getContext().authentication).isNull()
    }

    companion object {
        private const val PATH = "/api/v1/admin/users/"

        @JvmStatic
        fun rejectedTokens(): Stream<Arguments> {
            return Stream.of(
                Arguments.of(null, "인증 토큰이 필요합니다."),
                Arguments.of("Bearer invalid", "유효하지 않거나 만료된 토큰입니다."),
            )
        }

        @JvmStatic
        fun failures(): Stream<Arguments> {
            return Stream.of(
                Arguments.of(UserNotFoundException(), 404, "USER_NOT_FOUND", "존재하지 않는 회원입니다."),
                Arguments.of(MemberCleanupUnavailableException(), 503, "MEMBER_CLEANUP_UNAVAILABLE", "회원이 남긴 글과 쪽지 정리가 완료되지 않았습니다. 회원 삭제를 다시 시도해 주세요."),
                Arguments.of(
                    DataAccessResourceFailureException("synthetic-private-query", SQLException("synthetic-private-password")),
                    500,
                    "INTERNAL_SERVER_ERROR",
                    "서버 내부 오류가 발생했습니다.",
                ),
            )
        }
    }
}
