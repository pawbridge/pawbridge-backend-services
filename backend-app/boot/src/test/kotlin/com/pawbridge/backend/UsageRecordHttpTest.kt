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
import jakarta.servlet.http.Cookie
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.dao.DataAccessResourceFailureException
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

    @ParameterizedTest
    @ValueSource(strings = ["", "/opt-out", "/opt-in"])
    fun `우리 사이트가 아닌 곳에서 보냈을 때__어느 주소든 부르면__403이고 아무것도 바꾸지 않는다`(path: String) {
        // given
        val foreign = post("/api/v1/usage-records$path").header("Origin", "https://outside.invalid")
            .contentType(MediaType.APPLICATION_JSON).content("{}").cookie(Cookie(VisitIdentity.NAME, "visitor"))

        // when
        val result = mvc.perform(foreign)

        // then
        result.andExpect(status().isForbidden()).andExpect(header().doesNotExist("Set-Cookie"))
        confirmVerified(recorder)
    }

    @Test
    fun `이용 기록을 끈 브라우저일 때__기록하면__받지 않는다`() {
        // given
        val off = batch().cookie(Cookie(VisitIdentity.NAME, "visitor"), Cookie(UsageRecordController.OFF_COOKIE, "1"))

        // when
        val result = mvc.perform(off)

        // then
        result.andExpect(status().isNoContent())
        confirmVerified(recorder)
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

    @Test
    fun `이용 기록을 끌 때__요청하면__기록을 지운 뒤 방문자 쿠키를 없애고 끔 표시를 남긴다`() {
        // given
        justRun { recorder.forget("visitor") }

        // when
        val response = mvc.perform(
            post("/api/v1/usage-records/opt-out").header("Origin", ORIGIN).cookie(Cookie(VisitIdentity.NAME, "visitor")),
        ).andExpect(status().isNoContent()).andReturn().response

        // then
        verify(exactly = 1) { recorder.forget("visitor") }
        val cookies = response.getHeaders("Set-Cookie")
        assertThat(cookies.single { it.startsWith(VisitIdentity.NAME + "=;") }).contains("Max-Age=0", "Path=/", "Secure", "HttpOnly")
        assertThat(cookies.single { it.startsWith(UsageRecordController.OFF_COOKIE + "=1") })
            .contains("Max-Age=34560000", "Path=/", "Secure", "SameSite=Lax").doesNotContain("HttpOnly", "Domain=")
    }

    @Test
    fun `기록을 지우지 못했을 때__끄기를 요청하면__끈 것처럼 답하지 않는다`() {
        // given
        every { recorder.forget(any()) } throws DataAccessResourceFailureException("synthetic-private-sql")

        // when
        val result = mvc.perform(
            post("/api/v1/usage-records/opt-out").header("Origin", ORIGIN).cookie(Cookie(VisitIdentity.NAME, "visitor")),
        )

        // then
        result.andExpect(status().is5xxServerError()).andExpect(header().doesNotExist("Set-Cookie"))
    }

    @Test
    fun `끈 뒤 다시 켤 때__요청하면__끔 표시만 없앤다`() {
        // given
        val request = post("/api/v1/usage-records/opt-in").header("Origin", ORIGIN).cookie(Cookie(UsageRecordController.OFF_COOKIE, "1"))

        // when
        val response = mvc.perform(request).andExpect(status().isNoContent()).andReturn().response

        // then
        assertThat(response.getHeaders("Set-Cookie").single()).startsWith(UsageRecordController.OFF_COOKIE + "=;").contains("Max-Age=0")
        confirmVerified(recorder)
    }

    private companion object {
        const val ORIGIN = "https://www.fixture.invalid"
        const val PHONE = "Mozilla/5.0 (iPhone; CPU iPhone OS 27_2 like Mac OS X)"
    }
}
