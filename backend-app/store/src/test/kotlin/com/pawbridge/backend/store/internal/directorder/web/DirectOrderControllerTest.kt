package com.pawbridge.backend.store.internal.directorder.web

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.pawbridge.backend.store.internal.application.StoreInvalidRequestException
import com.pawbridge.backend.store.internal.directorder.application.DirectOrders
import com.pawbridge.backend.store.internal.directorder.application.OrderActorRejectedException
import com.pawbridge.backend.store.internal.rejection
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import org.postgresql.util.PSQLException
import org.postgresql.util.ServerErrorMessage
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.MediaType
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.AuthenticationException
import org.springframework.security.core.GrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.transaction.TransactionSystemException
import java.time.LocalDateTime
import java.util.stream.Stream
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException

class DirectOrderControllerTest {
    private val orders: DirectOrders = mockk<DirectOrders>()
    private val json: ObjectMapper = ObjectMapper().registerModule(JavaTimeModule())
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
    private val command = DirectOrders.Command(80L, 2, "fixture receiver", "fixture phone", "fixture address", "fixture message")
    private val request =
        "{\"skuId\":80,\"quantity\":2,\"receiverName\":\"fixture receiver\",\"receiverPhone\":\"fixture phone\"," +
            "\"deliveryAddress\":\"fixture address\",\"deliveryMessage\":\"fixture message\",\"userId\":99}"
    private val response = DirectOrders.OrderDetails(
        9007199254740993L, "fixture-uuid", 7L, 9007199254740993L, "PENDING", "READY",
        "fixture receiver", "fixture phone", "fixture address", "fixture message",
        LocalDateTime.of(2026, 10, 20, 22, 0, 1, 123456789),
        listOf(DirectOrders.Item("fixture product", "CURRENT-80", 9007199254740993L, 2)),
    )
    private lateinit var mvc: MockMvc

    @BeforeEach
    fun setup() {
        SecurityContextHolder.clearContext()
        mvc = MockMvcBuilders.standaloneSetup(DirectOrderController(orders), OrderReadController(orders))
            .setCustomArgumentResolvers(AuthenticationPrincipalArgumentResolver())
            .setMessageConverters(MappingJackson2HttpMessageConverter(json)).build()
    }

    @AfterEach
    fun clear() {
        SecurityContextHolder.clearContext()
    }

    private fun current(member: Any) {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(member, "unused", listOf<GrantedAuthority>())
    }

    private fun fullResponse(bytes: ByteArray) {
        val node = json.readTree(bytes)
        assertEquals(12, node.size())
        assertFalse(node.has("data"))
        assertEquals(json.readTree(json.writeValueAsBytes(response)), node)
        assertEquals(4, node.get("items").get(0).size())
        assertEquals(9007199254740993L, node.get("orderId").longValue())
        assertEquals(9007199254740993L, node.get("items").get(0).get("price").longValue())
        assertEquals("2026-10-20T22:00:01.123456789", node.get("createdAt").asText())
    }

    @Test
    fun `검증된 Long 회원과 위조된 사용자 출처가 있을 때__구매하면__검증된 회원과 전체 요청을 넘기고 원본 응답을 돌려준다`() {
        // given
        current(7L)

        every { orders.create(any(), any()) } returns response

        // when
        val bytes =
            mvc.perform(
                post("/api/v1/orders/direct").param("userId", "99").header("X-User-Id", "99")
                    .contentType(MediaType.APPLICATION_JSON).content(request),
            ).andExpect(status().isCreated()).andReturn().response.contentAsByteArray

        // then
        fullResponse(bytes)
        verify(exactly = 1) { orders.create(7, command) }
        confirmVerified(orders)
    }

    @Test
    fun `검증된 Long 회원과 위조된 사용자 쿼리가 있을 때__주문을 조회하면__검증된 회원만 쓰고 전체 주문을 돌려준다`() {
        // given
        current(7L)

        every { orders.get(any(), any()) } returns response

        // when
        val bytes = mvc.perform(get("/api/v1/orders/9007199254740993").param("userId", "99").header("X-User-Id", "99"))
            .andExpect(status().isOk()).andReturn().response.contentAsByteArray

        // then
        fullResponse(bytes)
        verify(exactly = 1) { orders.get(7, 9007199254740993L) }
        confirmVerified(orders)
    }

    @ParameterizedTest
    @MethodSource("invalidPrincipals")
    fun `주체가 없거나 Long이 아니고 사용자가 위조됐을 때__접근하면__애플리케이션 호출 전에 인증 예외로 멈춘다`(
        kind: String,
        method: String,
    ) {
        // given
        if (kind == "text") {
            current("99")
        }
        val call = if (method == "POST") {
            post("/api/v1/orders/direct").contentType(MediaType.APPLICATION_JSON).content(request)
        } else {
            get("/api/v1/orders/33")
        }

        // when
        val rejection = mvc.rejection(call.param("userId", "99").header("X-User-Id", "99"))

        // then
        assertInstanceOf(AuthenticationException::class.java, rejection)
        confirmVerified(orders)
    }

    @ParameterizedTest
    @MethodSource("invalidRequests")
    fun `잘못된 SKU나 수량일 때__구매하면__애플리케이션 호출 없이 그 필드 하나의 한국어 검증 문구로 멈춘다`(
        body: String,
        field: String,
        message: String,
    ) {
        // given
        current(7L)

        // when
        val rejection = mvc.rejection(
            post("/api/v1/orders/direct").contentType(MediaType.APPLICATION_JSON).content(body),
        )

        // then
        val invalid = assertInstanceOf(MethodArgumentNotValidException::class.java, rejection)
        val errors = invalid.bindingResult.fieldErrors.map { error -> error.field to error.defaultMessage }
        assertEquals(listOf(field to message), errors)
        confirmVerified(orders)
    }

    @ParameterizedTest
    @ValueSource(strings = ["bad", "9223372036854775808"])
    fun `해석할 수 없는 주문 ID일 때__조회하면__애플리케이션 호출 없이 orderId 형식 오류로 멈춘다`(orderId: String) {
        // given
        current(7L)

        // when
        val rejection = mvc.rejection(get("/api/v1/orders/{orderId}", orderId))

        // then
        val mismatch = assertInstanceOf(MethodArgumentTypeMismatchException::class.java, rejection)
        assertEquals("orderId", mismatch.name)
        confirmVerified(orders)
    }

    @ParameterizedTest
    @MethodSource("failures")
    fun `행위자 거부나 입력 거절이나 트랜잭션 실패나 문자셋 제약 위반이 날 때__구매하면__그 예외를 그대로 전파한다`(
        failure: RuntimeException,
    ) {
        // given
        current(7L)

        every { orders.create(any(), any()) } throws failure

        // when
        val rejection = mvc.rejection(
            post("/api/v1/orders/direct").contentType(MediaType.APPLICATION_JSON).content(request),
        )

        // then
        assertSame(failure, rejection)
        verify(exactly = 1) { orders.create(7, command) }
        confirmVerified(orders)
    }

    @Test
    fun `회원이 접근할 수 없는 주문일 때__조회하면__서비스의 입력 거절 예외를 그대로 전파한다`() {
        // given
        current(7L)
        val failure = StoreInvalidRequestException("private owner")

        every { orders.get(any(), any()) } throws failure

        // when
        val rejection = mvc.rejection(get("/api/v1/orders/33"))

        // then
        assertSame(failure, rejection)
        verify(exactly = 1) { orders.get(7, 33) }
        confirmVerified(orders)
    }

    @ParameterizedTest
    @ValueSource(strings = ["/api/v1/orders/uuid/fixture", "/api/v1/orders/33/payment", "/api/v1/orders/cart/direct"])
    fun `승인되지 않은 인접 흐름일 때__요청하면__직접 주문 핸들러 없이 404를 돌려준다`(path: String) {
        // given
        current(7L)

        // when
        val result = mvc.perform(get(path))

        // then
        result.andExpect(status().isNotFound())
        confirmVerified(orders)
    }

    companion object {
        @JvmStatic
        fun invalidPrincipals(): Stream<Arguments> {
            return Stream.of("missing", "text")
                .flatMap { kind -> Stream.of("POST", "GET").map { method -> Arguments.of(kind, method) } }
        }

        @JvmStatic
        fun invalidRequests(): Stream<Arguments> = Stream.of(
            Arguments.of("{\"skuId\":80,\"quantity\":0}", "quantity", "수량은 1개 이상이어야 합니다."),
            Arguments.of("{\"skuId\":80,\"quantity\":-1}", "quantity", "수량은 1개 이상이어야 합니다."),
            Arguments.of("{\"skuId\":0,\"quantity\":2}", "skuId", "상품 옵션이 올바르지 않습니다."),
            Arguments.of("{\"quantity\":2}", "skuId", "상품 옵션을 선택해 주세요."),
            Arguments.of("{\"skuId\":80}", "quantity", "수량을 입력해 주세요."),
        )

        @JvmStatic
        fun failures(): Stream<Arguments> = Stream.of(
            Arguments.of(OrderActorRejectedException()),
            Arguments.of(StoreInvalidRequestException("private account and shipping")),
            Arguments.of(DataAccessResourceFailureException("private account and shipping")),
            Arguments.of(TransactionSystemException("private account and shipping")),
            Arguments.of(DataIntegrityViolationException("private fixture", charsetViolation())),
        )

        /**
         * 주문 문자셋 제약을 어긴 flush 실패. 어떤 실패를 400으로 바꾸는지는 상점 문자셋 변환기 시험이 보고,
         * 컨트롤러는 다른 실패와 똑같이 그대로 내보낸다.
         */
        private fun charsetViolation(): PSQLException {
            return PSQLException(
                ServerErrorMessage(
                    "SERROR\u0000C23514\u0000Mprivate_fixture_value\u0000Dprivate_fixture_row\u0000s" +
                        "pawbridge_store\u0000nck_rollback_charset_orders\u0000",
                ),
            )
        }
    }
}
