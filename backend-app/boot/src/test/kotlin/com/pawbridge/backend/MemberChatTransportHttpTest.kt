package com.pawbridge.backend

import com.pawbridge.backend.boot.configuration.ReadSecurityConfiguration
import com.pawbridge.backend.boot.web.CommonExceptionHandler
import com.pawbridge.backend.community.internal.chat.application.MemberChat
import com.pawbridge.backend.community.internal.chat.application.MemberChatModels
import com.pawbridge.backend.community.internal.chat.application.MemberChatRejectedException
import com.pawbridge.backend.community.internal.chat.infrastructure.MemberChatTickets
import com.pawbridge.backend.community.internal.chat.web.MemberChatController
import com.ninjasquad.springmockk.MockkBean
import com.pawbridge.backend.user.api.ContactMember
import io.jsonwebtoken.Jwts
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.test.context.ContextConfiguration
import org.springframework.test.json.JsonCompareMode
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.util.Date
import java.util.UUID
import java.util.stream.Stream

@WebMvcTest(
    controllers = [MemberChatController::class],
    properties = ["pawbridge.chat.enabled=true"],
    excludeAutoConfiguration = [UserDetailsServiceAutoConfiguration::class],
)
@ContextConfiguration(
    classes = [
        MemberChatController::class,
        ReadSecurityConfiguration::class,
        F3TestInputs.SecurityInputs::class,
        CommonExceptionHandler::class,
    ],
)
class MemberChatTransportHttpTest {
    @Autowired
    lateinit var mvc: MockMvc

    @MockkBean
    lateinit var chat: MemberChat

    @MockkBean
    lateinit var tickets: MemberChatTickets

    @Test
    fun `검증된 신원과 위조 헤더일 때__방 목록을 조회하면__검증된 소유자만 넘긴다`() {
        // given
        val room = UUID.fromString("00000000-0000-0000-0000-000000000001")

        every { chat.rooms(any(), any()) } returns MemberChatModels.RoomPage(listOf(), null)
        every { chat.messages(any(), any(), any(), any()) } returns MemberChatModels.MessagePage(listOf(), null, 0)

        // when
        val rooms = mvc.perform(
            get("/api/v1/chats")
                .header("Authorization", "Bearer " + F3TestInputs.token(7, "ROLE_USER"))
                .header("X-User-Id", "99")
                .header("X-Auth-Expires-At", "1"),
        )
        val messages = mvc.perform(
            get("/api/v1/chats/" + room + "/messages")
                .queryParam("before", "1")
                .header("Authorization", "Bearer " + F3TestInputs.token(7, "ROLE_USER")),
        )

        // then
        rooms
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.content").isEmpty())
            .andExpect(header().doesNotExist("Set-Cookie"))
        messages
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.content").isEmpty())
        verify(exactly = 1) { chat.rooms(7, null) }
        verify(exactly = 1) { chat.messages(7, room, 1L, null) }
        confirmVerified(tickets)
    }

    @Test
    fun `서명된 만료와 위조 만료 헤더일 때__티켓을 발급하면__검증된 만료에만 티켓을 묶는다`() {
        // given
        val expires = (System.currentTimeMillis() / 1000 + 600) * 1000
        val token = Jwts.builder()
            .claim("userId", 7L)
            .claim("role", "ROLE_USER")
            .expiration(Date(expires))
            .signWith(F3TestInputs.KEY)
            .compact()

        every { chat.active(any()) } returns ContactMember(7, "synthetic", true, false)
        every { tickets.issue(any(), any()) } returns MemberChatTickets.Ticket("a".repeat(64), expires)

        // when
        val result = mvc.perform(
            post("/api/v1/chats/connection-ticket")
                .header("Authorization", "Bearer $token")
                .header("X-User-Id", "99")
                .header("X-Auth-Expires-At", Long.MAX_VALUE),
        )

        // then
        result
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.expiresAt").value(expires))
        verifyOrder {
            chat.active(7)
            tickets.issue(7, expires)
        }
        confirmVerified(chat, tickets)
    }

    @Test
    fun `만료가 없는 서명 토큰이 주어졌을 때__위조 만료 헤더로 티켓을 요청하면__업무 호출 전에 거절한다`() {
        // given
        val request = post("/api/v1/chats/connection-ticket")
            .header("X-User-Id", "7")
            .header("X-Auth-Expires-At", Long.MAX_VALUE)
            .header(
                "Authorization",
                "Bearer " + Jwts.builder().claim("userId", 7L).claim("role", "ROLE_USER").signWith(F3TestInputs.KEY).compact(),
            )

        // when
        val result = mvc.perform(request)

        // then
        result
            .andExpect(status().isUnauthorized())
            .andExpect(content().json(errorBody(401, "LOGIN_REQUIRED", "로그인이 만료되었습니다."), JsonCompareMode.STRICT))
        confirmVerified(chat, tickets)
    }

    @ParameterizedTest
    @MethodSource("failures")
    fun `업무 거절이나 예상 못 한 오류가 났을 때__방 목록을 조회하면__상태와 오류 코드와 문구를 공통 모양으로 돌려준다`(
        failure: RuntimeException,
        status: Int,
        errorCode: String,
        message: String,
    ) {
        // given
        every { chat.rooms(any(), any()) } throws failure

        // when
        val result = mvc.perform(
            get("/api/v1/chats").header("Authorization", "Bearer " + F3TestInputs.token(7, "ROLE_USER")),
        )

        // then
        result
            .andExpect(status().`is`(status))
            .andExpect(content().json(errorBody(status, errorCode, message), JsonCompareMode.STRICT))
    }

    @Test
    fun `상대 회원 번호 형식이 틀렸을 때__기존 대화를 조회하면__업무 호출 없이 칸 이름을 담은 400을 돌려준다`() {
        // given
        val request = get("/api/v1/chats/with/not-a-number")
            .header("Authorization", "Bearer " + F3TestInputs.token(7, "ROLE_USER"))

        // when
        val result = mvc.perform(request)

        // then
        result
            .andExpect(status().isBadRequest())
            .andExpect(
                content().json(errorBody(400, "BAD_REQUEST", "요청 값 'member'의 형식이 올바르지 않습니다."), JsonCompareMode.STRICT),
            )
        confirmVerified(chat, tickets)
    }

    companion object {
        @JvmStatic
        fun failures(): Stream<Arguments> {
            return Stream.of(
                Arguments.of(
                    MemberChatRejectedException(404, "CHAT_ROOM_NOT_FOUND", "대화를 찾을 수 없습니다."),
                    404,
                    "CHAT_ROOM_NOT_FOUND",
                    "대화를 찾을 수 없습니다.",
                ),
                Arguments.of(
                    MemberChatRejectedException(403, "CHAT_BLOCKED", "차단된 상대에게 메시지를 보낼 수 없습니다."),
                    403,
                    "CHAT_BLOCKED",
                    "차단된 상대에게 메시지를 보낼 수 없습니다.",
                ),
                Arguments.of(
                    IllegalStateException("synthetic-private-detail"),
                    500,
                    "INTERNAL_SERVER_ERROR",
                    "서버 내부 오류가 발생했습니다.",
                ),
            )
        }
    }

}
