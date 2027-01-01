package com.pawbridge.backend

import com.ninjasquad.springmockk.MockkBean
import com.pawbridge.backend.boot.configuration.ReadSecurityConfiguration
import com.pawbridge.backend.boot.web.CommonExceptionHandler
import com.pawbridge.backend.community.internal.usage.application.UsageClient
import com.pawbridge.backend.community.internal.usage.application.UsageDevice
import com.pawbridge.backend.community.internal.usage.application.UsageItem
import com.pawbridge.backend.community.internal.usage.application.UsageRecorder
import com.pawbridge.backend.community.internal.usage.application.UsageTraffic
import com.pawbridge.backend.community.internal.usage.web.UsageRecordController
import com.pawbridge.backend.community.internal.visit.application.VisitCollectionRejectedException
import com.pawbridge.backend.community.internal.visit.application.VisitIdentity
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.justRun
import io.mockk.verify
import io.mockk.verifySequence
import jakarta.servlet.http.Cookie
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.http.MediaType
import org.springframework.test.context.ContextConfiguration
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

@WebMvcTest(
    controllers = [UsageRecordController::class],
    properties = [
        "pawbridge.visits.enabled=true", "pawbridge.visits.collection-enabled=true", "pawbridge.usage-records.enabled=true",
    ],
    excludeAutoConfiguration = [UserDetailsServiceAutoConfiguration::class],
)
@ContextConfiguration(
    classes = [
        UsageRecordController::class,
        ReadSecurityConfiguration::class,
        F3TestInputs.SecurityInputs::class,
        UsageRecordHttpTest.Inputs::class,
        CommonExceptionHandler::class,
    ],
)
class UsageRecordHttpTest {
    @Autowired
    lateinit var mvc: MockMvc

    @MockkBean
    lateinit var recorder: UsageRecorder

    @TestConfiguration(proxyBeanMethods = false)
    class Inputs {
        @Bean
        fun origins(): String = ORIGIN
    }

    private fun batch(automation: String = "false"): MockHttpServletRequestBuilder =
        post("/api/v1/usage-records")
            .header("Origin", ORIGIN)
            .contentType(MediaType.APPLICATION_JSON)
            .content("""{"automation":$automation,"items":[{"action":"CLICK","page":"/animals","pageId":"p","name":"search"}]}""")

    @Test
    fun `방문자 쿠키와 휴대기기로 보냈을 때__기록하면__기기 종류만 넘기고 본문과 쿠키 없이 204다`() {
        // given
        justRun { recorder.record(any(), any(), any()) }

        // when
        val result = mvc.perform(batch().header("User-Agent", PHONE).cookie(Cookie(VisitIdentity.NAME, "visitor")))

        // then
        result.andExpect(status().isNoContent())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(header().doesNotExist("Set-Cookie"))
        verify(exactly = 1) {
            recorder.record(
                "visitor",
                UsageClient(UsageTraffic.NORMAL, UsageDevice.MOBILE),
                listOf(UsageItem(action = "CLICK", page = "/animals", pageId = "p", name = "search")),
            )
        }
    }

    @Test
    fun `로그인 토큰이 유효하거나 틀렸을 때__기록하면__유효할 때만 회원 번호를 넘기고 둘 다 받는다`() {
        // given
        justRun { recorder.record(any(), any(), any()) }
        val tokens = listOf(F3TestInputs.token(7, "ROLE_USER"), "synthetic-invalid-token")

        // when
        val results = tokens.map { mvc.perform(batch().header("Authorization", "Bearer $it")) }

        // then
        results.forEach { it.andExpect(status().isNoContent()) }
        verifySequence {
            recorder.record(null, match { it.memberId == 7L }, any())
            recorder.record(null, match { it.memberId == null }, any())
        }
    }

    @ParameterizedTest
    @CsvSource(
        "Mozilla/5.0 (compatible; ExaSearchBot/1.0), false, BOT",
        "Mozilla/5.0 (Windows NT 10.0; compatible; Yeti/1.1; +https://naver.me/spd), false, BOT",
        "Mozilla/5.0 (Windows NT 10.0) Chrome/159.0, true, AUTOMATION",
        "Mozilla/5.0 (Windows NT 10.0) Chrome/159.0, false, NORMAL",
    )
    fun `로봇이나 자동 조종 브라우저일 때__기록하면__버리지 않고 종류를 표시해 넘긴다`(agent: String, automation: String, expected: UsageTraffic) {
        // given
        justRun { recorder.record(any(), any(), any()) }

        // when
        mvc.perform(batch(automation).header("User-Agent", agent)).andExpect(status().isNoContent())

        // then
        verify(exactly = 1) { recorder.record(null, match { it.traffic == expected }, any()) }
    }

    @Test
    fun `우리 사이트가 아닌 곳에서 보냈을 때__기록하면__403이고 저장하지 않는다`() {
        // given
        val foreign = post("/api/v1/usage-records").header("Origin", "https://outside.invalid")
            .contentType(MediaType.APPLICATION_JSON).content("{}").cookie(Cookie(VisitIdentity.NAME, "visitor"))

        // when
        val result = mvc.perform(foreign)

        // then
        result.andExpect(status().isForbidden()).andExpect(header().doesNotExist("Set-Cookie"))
        confirmVerified(recorder)
    }

    @Test
    fun `줄 자리에 빈 값이 있을 때__기록하면__그 자리만 빼고 넘긴다`() {
        // given
        justRun { recorder.record(any(), any(), any()) }
        val request = post("/api/v1/usage-records").header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON)
            .content("""{"items":[null,{"action":"CLICK","page":"/animals","pageId":"p"}]}""")

        // when
        val result = mvc.perform(request)

        // then
        result.andExpect(status().isNoContent())
        verify(exactly = 1) { recorder.record(null, any(), listOf(UsageItem(action = "CLICK", page = "/animals", pageId = "p"))) }
    }

    @Test
    fun `쿠키가 없거나 줄이 너무 많을 때__기록하면__쿠키는 409로 알리고 줄은 50개까지만 넘긴다`() {
        // given
        every { recorder.record(null, any(), any()) } throws
            VisitCollectionRejectedException(VisitCollectionRejectedException.Reason.COOKIE)
        justRun { recorder.record("visitor", any(), any()) }
        val many = (1..60).joinToString(",") { """{"action":"CLICK","page":"/animals","pageId":"p"}""" }

        // when
        val missing = mvc.perform(batch())
        val long = mvc.perform(
            post("/api/v1/usage-records").header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON)
                .content("""{"items":[$many]}""").cookie(Cookie(VisitIdentity.NAME, "visitor")),
        )

        // then
        missing.andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("VISIT_COOKIE_RESET_REQUIRED"))
        long.andExpect(status().isNoContent())
        verify(exactly = 1) { recorder.record("visitor", any(), match { it.size == 50 }) }
    }

    private companion object {
        const val ORIGIN = "https://www.fixture.invalid"
        const val PHONE = "Mozilla/5.0 (iPhone; CPU iPhone OS 27_2 like Mac OS X)"
    }
}
