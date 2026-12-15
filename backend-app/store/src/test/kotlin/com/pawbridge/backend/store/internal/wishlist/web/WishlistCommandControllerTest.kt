package com.pawbridge.backend.store.internal.wishlist.web

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.pawbridge.backend.store.internal.application.StoreInvalidRequestException
import com.pawbridge.backend.store.internal.rejection
import com.pawbridge.backend.store.internal.wishlist.application.WishlistCommands
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.http.MediaType
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.AuthenticationException
import org.springframework.security.core.GrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.transaction.CannotCreateTransactionException
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import java.time.LocalDateTime
import java.util.stream.Stream

class WishlistCommandControllerTest {
    private val commands: WishlistCommands = mockk<WishlistCommands>()
    private val json: ObjectMapper = ObjectMapper().registerModule(JavaTimeModule())
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
    private lateinit var mvc: MockMvc

    @BeforeEach
    fun setup() {
        SecurityContextHolder.clearContext()
        mvc = MockMvcBuilders.standaloneSetup(WishlistCommandController(commands))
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

    @Test
    fun `인증된 회원이고 본문과 헤더의 사용자가 위조됐을 때__찜을 추가하면__인증 주체를 쓰고 원래의 201 응답을 그대로 돌려준다`() {
        // given
        current(7L)

        every { commands.add(any(), any()) } returns WishlistCommands.Added(
            9007199254740993L, 7L, 80L, "SKU", 9L, "상품", null,
            9007199254740993L, mutableMapOf("색상" to "파랑"), LocalDateTime.of(2026, 10, 20, 9, 0, 1, 123456789),
        )

        // when
        val body = mvc.perform(
            post("/api/v1/wishlists").header("X-User-Id", "99").contentType(MediaType.APPLICATION_JSON)
                .content("{\"skuId\":80,\"userId\":99}"),
        ).andExpect(status().isCreated()).andReturn().response.contentAsByteArray

        // then
        val node = json.readTree(body)
        assertEquals(10, node.size())
        assertFalse(node.has("data"))
        assertEquals(7L, node.get("userId").longValue())
        assertEquals(9007199254740993L, node.get("wishlistId").longValue())
        assertEquals(9007199254740993L, node.get("price").longValue())
        assertTrue(node.get("productImageUrl").isNull)
        assertEquals("파랑", node.get("options").get("색상").asText())
        assertEquals("2026-10-20T09:00:01.123456789", node.get("createdAt").asText())
        verify(exactly = 1) { commands.add(7L, 80L) }
    }

    @Test
    fun `인증된 회원이고 쿼리의 사용자가 위조됐을 때__SKU로 찜을 삭제하면__인증 주체를 쓰고 204를 돌려준다`() {
        // given
        current(7L)

        justRun { commands.removeByMemberAndSku(any(), any()) }

        // when
        mvc.perform(delete("/api/v1/wishlists").param("userId", "99").param("skuId", "80").header("X-User-Id", "99"))
            .andExpect(status().isNoContent()).andExpect(content().string(""))

        // then
        verify(exactly = 1) { commands.removeByMemberAndSku(7L, 80L) }
    }

    @ParameterizedTest
    @MethodSource("invalidPrincipals")
    fun `인증 주체가 없거나 Long이 아니고 사용자가 위조됐을 때__찜 명령을 보내면__명령 호출 없이 인증 예외로 멈춘다`(
        principal: String,
        operation: String,
    ) {
        // given
        if (principal == "text") {
            current("99")
        }

        // when
        val rejection = mvc.rejection(request(operation).param("userId", "99").header("X-User-Id", "99"))

        // then
        assertInstanceOf(AuthenticationException::class.java, rejection)
        confirmVerified(commands)
    }

    @ParameterizedTest
    @ValueSource(longs = [33L, 9007199254740993L])
    fun `인증된 회원이고 사용자 출처가 위조됐을 때__ID로 찜을 삭제하면__인증 주체만 쓰고 204를 돌려준다`(
        wishlistId: Long,
    ) {
        // given
        current(7L)

        justRun { commands.removeById(any(), any()) }

        // when
        mvc.perform(
            delete("/api/v1/wishlists/{wishlistId}", wishlistId).param("userId", "99").header("X-User-Id", "99")
                .contentType(MediaType.APPLICATION_JSON).content("{\"userId\":99}"),
        ).andExpect(status().isNoContent()).andExpect(content().string(""))

        // then
        verify(exactly = 1) { commands.removeById(7L, wishlistId) }
        confirmVerified(commands)
    }

    @ParameterizedTest
    @MethodSource("wrongTypes")
    fun `해석할 수 없는 찜 ID나 SKU일 때__찜을 삭제하면__명령 호출 없이 그 변수의 형식 오류로 멈춘다`(
        field: String,
        value: String,
    ) {
        // given
        current(7L)
        val call = if (field == "wishlistId") {
            delete("/api/v1/wishlists/{wishlistId}", value)
        } else {
            delete("/api/v1/wishlists").param("skuId", value)
        }

        // when
        val rejection = mvc.rejection(call)

        // then
        val mismatch = assertInstanceOf(MethodArgumentTypeMismatchException::class.java, rejection)
        assertEquals(field, mismatch.name)
        confirmVerified(commands)
    }

    @ParameterizedTest
    @MethodSource("failures")
    fun `찜 명령이 거절되거나 데이터베이스와 트랜잭션이 실패할 때__찜 명령을 보내면__그 예외를 그대로 전파한다`(
        operation: String,
        failure: RuntimeException,
    ) {
        // given
        current(7L)

        if (operation == "add") {
            every { commands.add(any(), any()) } throws failure
        } else if (operation == "removeBySku") {
            every { commands.removeByMemberAndSku(any(), any()) } throws failure
        } else {
            every { commands.removeById(any(), any()) } throws failure
        }

        // when
        val rejection = mvc.rejection(request(operation))

        // then
        assertSame(failure, rejection)
    }

    companion object {
        fun request(operation: String): MockHttpServletRequestBuilder {
            return when (operation) {
                "add" -> post("/api/v1/wishlists").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"skuId\":80,\"userId\":99}")
                "removeBySku" -> delete("/api/v1/wishlists").param("skuId", "80")
                else -> delete("/api/v1/wishlists/33")
            }
        }

        @JvmStatic
        fun invalidPrincipals(): Stream<Arguments> {
            return Stream.of("missing", "text").flatMap { principal ->
                Stream.of("add", "removeBySku", "removeById").map { operation -> Arguments.of(principal, operation) }
            }
        }

        @JvmStatic
        fun wrongTypes(): Stream<Arguments> = Stream.of(
            Arguments.of("wishlistId", "bad"),
            Arguments.of("wishlistId", "9223372036854775808"),
            Arguments.of("wishlistId", "33.0"),
            Arguments.of("skuId", "bad"),
        )

        @JvmStatic
        fun failures(): Stream<Arguments> = Stream.of(
            Arguments.of("add", IllegalStateException("이미 찜한 상품입니다.")),
            Arguments.of("add", StoreInvalidRequestException("SKU를 찾을 수 없습니다: 80")),
            Arguments.of("add", RuntimeException("private SQL detail")),
            Arguments.of("removeBySku", StoreInvalidRequestException("찜을 찾을 수 없습니다.")),
            Arguments.of("removeById", DataAccessResourceFailureException("private delete SQL")),
            Arguments.of("removeById", CannotCreateTransactionException("private delete transaction")),
        )
    }
}
