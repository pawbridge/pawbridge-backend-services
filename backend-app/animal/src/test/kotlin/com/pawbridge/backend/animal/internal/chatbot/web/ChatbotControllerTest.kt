package com.pawbridge.backend.animal.internal.chatbot.web

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.fasterxml.jackson.databind.ObjectMapper
import com.pawbridge.backend.animal.internal.chatbot.infrastructure.dto.ChatbotMessageRequest
import com.pawbridge.backend.animal.internal.chatbot.infrastructure.dto.ChatbotMessageResponse
import com.pawbridge.backend.animal.internal.chatbot.infrastructure.exception.ChatbotRateLimitExceededException
import com.pawbridge.backend.animal.internal.chatbot.infrastructure.service.ChatbotService
import com.pawbridge.backend.animal.internal.rejection
import feign.FeignException
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.util.stream.Stream
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import org.slf4j.LoggerFactory
import org.springframework.core.MethodParameter
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.support.WebDataBinderFactory
import org.springframework.web.context.request.NativeWebRequest
import org.springframework.web.method.support.HandlerMethodArgumentResolver
import org.springframework.web.method.support.ModelAndViewContainer
import org.springframework.http.MediaType
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean
import org.springframework.web.bind.MethodArgumentNotValidException

class ChatbotControllerTest {
    private val service = mockk<ChatbotService>()
    private val json = ObjectMapper()
    private val validator = LocalValidatorFactoryBean()
    private lateinit var mvc: MockMvc

    /** 보안 체인이 넘기는 인증 주체. 공개 경로라 기본은 비로그인(null)이다. */
    private var principal: Long? = null

    @BeforeEach
    fun setup() {
        validator.afterPropertiesSet()
        mvc = MockMvcBuilders.standaloneSetup(ChatbotController(service))
            .setControllerAdvice(ChatbotExceptionHandler())
            .setValidator(validator)
            .setMessageConverters(MappingJackson2HttpMessageConverter(json))
            .setCustomArgumentResolvers(
                object : HandlerMethodArgumentResolver {
                    override fun supportsParameter(parameter: MethodParameter): Boolean {
                        return parameter.hasParameterAnnotation(AuthenticationPrincipal::class.java)
                    }

                    override fun resolveArgument(
                        parameter: MethodParameter,
                        container: ModelAndViewContainer?,
                        request: NativeWebRequest,
                        binders: WebDataBinderFactory?,
                    ): Any? {
                        return principal
                    }
                },
            )
            .build()
    }

    @Test
    fun `로그인한 요청일 때__전송하면__인증 주체의 회원 번호를 서비스에 넘기고 질의 문자열 회원 번호는 쓰지 않는다`() {
        // given
        principal = 7L
        val input = ChatbotMessageRequest(null, "입양 문의")
        every { service.createMessage(any(), any(), any(), any(), any()) } returns
            ChatbotMessageResponse("owned-session", "답변", "주의", "fixture")

        // when
        mvc.perform(
            post("/api/v1/animals/41/chat/messages?memberId=99")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(input)),
        ).andExpect(status().isOk())

        // then
        verify(exactly = 1) { service.createMessage(41L, input, 7L, any(), any()) }
        confirmVerified(service)
    }

    @AfterEach
    fun close() {
        validator.close()
    }

    @Test
    fun `익명 요청에 유효한 본문과 UUID가 아닌 세션 문자열이 있을 때__전송하면__원래 요청을 넘기고 필드 여섯 개의 응답을 그대로 돌려준다`() {
        // given
        val input = ChatbotMessageRequest("not-a-uuid", "입양 문의")
        val result = ChatbotMessageResponse("owned-session", "답변", "주의", "fixture")

        every { service.createMessage(any(), any(), any(), any(), any()) } returns result

        // when
        val body = json.readTree(
            mvc.perform(
                post("/api/v1/animals/41/chat/messages")
                    .header("X-User-Id", "99")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsBytes(input)),
            ).andExpect(status().isOk()).andReturn().response.contentAsByteArray,
        )

        // then
        assertEquals(json.readTree(json.writeValueAsBytes(result)), body)
        // 기존 네 칸 + 건강 해설 RAG의 sources, healthCards(없으면 빈 목록)
        assertEquals(6, body.size())
        assertEquals(0, body.get("sources").size())
        assertEquals(0, body.get("healthCards").size())
        assertFalse(body.has("data"))
        assertFalse(body.has("code"))
        verify(exactly = 1) { service.createMessage(41L, input, null, any(), any()) }
        confirmVerified(service)
    }

    @ParameterizedTest
    @MethodSource("invalid")
    fun `원래 본문 제약을 어긴 요청일 때__전송하면__서비스 효과보다 먼저 한국어 제약 문구로 거절한다`(
        request: ChatbotMessageRequest,
        field: String,
        message: String,
    ) {
        // given
        // when
        val rejection = mvc.rejection(
            post("/api/v1/animals/41/chat/messages")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(request)),
        )

        // then
        // 응답 문구 "필드: 제약 문구"는 boot 공통 어드바이스가 만든다. 프론트는 400이면 이 문구를 화면에 보인다.
        assertThat(rejection).isInstanceOf(MethodArgumentNotValidException::class.java)
        val errors = (rejection as MethodArgumentNotValidException).bindingResult.fieldErrors
        assertThat(errors.map { error -> error.field to error.defaultMessage }).containsExactly(field to message)
        confirmVerified(service)
    }

    @Test
    fun `깨진 JSON일 때__전송하면__서비스 호출 없이 본문 해석 실패로 거절한다`() {
        // given
        // when
        val rejection = mvc.rejection(
            post("/api/v1/animals/41/chat/messages")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{broken"),
        )

        // then
        assertThat(rejection).isInstanceOf(HttpMessageNotReadableException::class.java)
        confirmVerified(service)
    }

    @Test
    fun `로컬 가드 결과일 때__전송하면__한도 429 대신 응답 200을 그대로 돌려준다`() {
        // given
        val result = ChatbotMessageResponse("owned-session", "보호동물 관련 질문을 입력해주세요.", "고정 주의문", "guard")

        every { service.createMessage(any(), any(), any(), any(), any()) } returns result

        // when
        val body = json.readTree(
            mvc.perform(
                post("/api/v1/animals/41/chat/messages")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"question\":\"주식 질문\"}"),
            ).andExpect(status().isOk()).andReturn().response.contentAsByteArray,
        )

        // then
        assertEquals(json.readTree(json.writeValueAsBytes(result)), body)
        // 기존 네 칸 + 건강 해설 RAG의 sources, healthCards(없으면 빈 목록)
        assertEquals(6, body.size())
        assertEquals(0, body.get("sources").size())
        assertEquals(0, body.get("healthCards").size())
        verify(exactly = 1) { service.createMessage(41L, any(), null, any(), any()) }
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "/api/animals/41/chat/messages",
            "/api/v1/animals/41/chat/message",
            "/api/v1/animals/41/chat/messages/admin",
        ],
    )
    fun `정규 경로가 아닐 때__전송하면__챗봇 컨트롤러 핸들러가 없다`(path: String) {
        // given
        // when
        val result = mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("{\"question\":\"입양 문의\"}"))

        // then
        result.andExpect(status().isNotFound())
        confirmVerified(service)
    }

    @ParameterizedTest
    @MethodSource("pythonFailures")
    fun `Python 챗봇 호출이 실패할 때__전송하면__500으로 답하고 오류 종류와 상류 상태만 로그에 남긴다`(
        failure: RuntimeException,
        expectedLog: String,
    ) {
        // given
        every { service.createMessage(any(), any(), any(), any(), any()) } throws failure
        val logger = LoggerFactory.getLogger(ChatbotExceptionHandler::class.java) as Logger
        val events = ListAppender<ILoggingEvent>()
        events.start()
        logger.addAppender(events)

        // when
        val body = try {
            mvc.perform(
                post("/api/v1/animals/41/chat/messages")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"question\":\"입양 문의\"}"),
            ).andExpect(status().`is`(500)).andReturn().response.contentAsByteArray
        } finally {
            logger.detachAppender(events)
        }

        // then
        val messages = events.list.map { event -> event.formattedMessage }
        assertEquals(listOf(expectedLog), messages)
        assertFalse(messages.any { message -> message.contains("private") || message.contains("입양 문의") })
        assertEquals(
            json.readTree("""{"code":500,"errorCode":"INTERNAL_SERVER_ERROR","message":"서버 내부 오류가 발생했습니다.","data":null}"""),
            json.readTree(body),
        )
    }

    @Test
    fun `업무 오류나 한도 초과일 때__전송하면__챗봇 어드바이스는 받지 않고 로그도 남기지 않는다`() {
        // given
        every { service.createMessage(any(), any(), any(), any(), any()) } throws ChatbotRateLimitExceededException()
        val logger = LoggerFactory.getLogger(ChatbotExceptionHandler::class.java) as Logger
        val events = ListAppender<ILoggingEvent>()
        events.start()
        logger.addAppender(events)

        // when
        val rejection = try {
            mvc.rejection(
                post("/api/v1/animals/41/chat/messages")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"question\":\"입양 문의\"}"),
            )
        } finally {
            logger.detachAppender(events)
        }

        // then
        assertThat(rejection).isInstanceOf(ChatbotRateLimitExceededException::class.java)
        assertTrue(events.list.isEmpty())
    }

    companion object {
        @JvmStatic
        fun invalid(): Stream<Arguments> = Stream.of(
            Arguments.of(ChatbotMessageRequest(null, null), "question", "질문을 입력해 주세요."),
            Arguments.of(ChatbotMessageRequest(null, "   "), "question", "질문을 입력해 주세요."),
            Arguments.of(ChatbotMessageRequest(null, "가".repeat(501)), "question", "질문은 500자 이하로 입력해 주세요."),
            Arguments.of(ChatbotMessageRequest("s".repeat(37), "입양 문의"), "sessionId", "대화 번호 형식이 올바르지 않습니다."),
        )

        @JvmStatic
        fun pythonFailures(): Stream<Arguments> = Stream.of(
            Arguments.of(
                PythonFailure(502, "private gemini body"),
                "Chatbot request failed: error=PythonFailure pythonStatus=502 cause=-",
            ),
            Arguments.of(
                PythonFailure(-1, "private connection detail", IllegalStateException("private")),
                "Chatbot request failed: error=PythonFailure pythonStatus=- cause=IllegalStateException",
            ),
        )
    }
}

/** Python 챗봇이 오류 상태로 답했을 때 Feign이 던지는 예외와 같은 모양(상태 코드와 응답 본문 메시지). */
private class PythonFailure(status: Int, message: String, cause: Throwable? = null) :
    FeignException(status, message, cause)
