package com.pawbridge.backend.animal.internal.healthnotes.infrastructure

import com.fasterxml.jackson.databind.ObjectMapper
import com.pawbridge.backend.animal.internal.healthnotes.application.HealthExpression
import com.pawbridge.backend.animal.internal.healthnotes.application.HealthNote
import com.pawbridge.backend.animal.internal.healthnotes.application.HealthNoteSource
import com.pawbridge.backend.animal.internal.healthnotes.application.HealthNotesUnavailableException
import feign.Client
import feign.Request
import feign.Response
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.IOException
import java.nio.charset.StandardCharsets

class PythonHealthNoteReaderTest {
    private val transport = mockk<Client>()
    private val mapper = ObjectMapper()
    private val reader = PythonHealthNoteReader("http://synthetic.invalid:1234", "synthetic-test-key", mapper, transport)

    @Test
    fun `파이썬이 풀이를 줄 때__읽으면__키와 원문을 POST로 보내고 받은 값을 모두 옮긴다`() {
        // given
        val request = slot<Request>()
        every { transport.execute(capture(request), any()) } answers {
            response(
                200,
                """
                [{"text":"사상충(-)","notes":[{"id":"heartworm-negative","title":"심장사상충 음성","summary":["요약"],
                "cautions":["주의"],"askShelter":["질문"],"basis":"notice","sources":[{"org":"기관","title":"문서",
                "url":"https://example.org/doc","checkedAt":"2026-12-16","language":"en"}]}]}]
                """.trimIndent(),
            )
        }

        // when
        val actual = reader.read("사상충(-), \"순함\"", "DOG")

        // then
        assertThat(actual).containsExactly(
            HealthExpression(
                "사상충(-)",
                listOf(
                    HealthNote(
                        "heartworm-negative", "심장사상충 음성", listOf("요약"), listOf("주의"), listOf("질문"),
                        listOf(HealthNoteSource("기관", "문서", "https://example.org/doc", "2026-12-16", "en")),
                    ),
                ),
            ),
        )
        assertThat(request.captured.httpMethod()).isEqualTo(Request.HttpMethod.POST)
        assertThat(request.captured.url()).isEqualTo("http://synthetic.invalid:1234/internal/chatbot/health-notes")
        assertThat(request.captured.headers()["X-Internal-Api-Key"]).containsExactly("synthetic-test-key")
        assertThat(request.captured.headers()["Content-Type"]).containsExactly("application/json")
        assertThat(mapper.readTree(request.captured.body()))
            .isEqualTo(mapper.createObjectNode().put("notice", "사상충(-), \"순함\"").put("species", "DOG"))
    }

    @Test
    fun `전송이 실패할 때__읽으면__재시도하지 않고 원인을 남기지 않은 이용 불가로 끝난다`() {
        // given
        every { transport.execute(any(), any()) } throws IOException("synthetic-test-key private body")

        // when
        val thrown = assertThatThrownBy { reader.read("피부병", "DOG") }

        // then
        thrown.isInstanceOf(HealthNotesUnavailableException::class.java).hasNoCause()
        verify(exactly = 1) { transport.execute(any(), any()) }
    }

    @ParameterizedTest
    @ValueSource(ints = [307, 401, 404, 500])
    fun `파이썬이 실패를 돌려줄 때__읽으면__빈 목록으로 감추지 않고 이용 불가로 끝난다`(status: Int) {
        // given
        every { transport.execute(any(), any()) } answers { response(status, "[]") }

        // when
        val thrown = assertThatThrownBy { reader.read("피부병", "DOG") }

        // then
        thrown.isInstanceOf(HealthNotesUnavailableException::class.java).hasNoCause()
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "null", "{}", "not-json", "[null]", "[{\"text\":\"피부병\"}]"])
    fun `약속과 다른 응답일 때__읽으면__이용 불가로 끝난다`(body: String) {
        // given
        every { transport.execute(any(), any()) } answers { response(200, body) }

        // when
        val thrown = assertThatThrownBy { reader.read("피부병", "DOG") }

        // then
        thrown.isInstanceOf(HealthNotesUnavailableException::class.java).hasNoCause()
    }

    @Test
    fun `내부 키가 비어 있을 때__읽으면__요청을 보내지 않고 이용 불가로 끝난다`() {
        // given
        val noKey = PythonHealthNoteReader("http://synthetic.invalid", " ", mapper, transport)

        // when
        val thrown = assertThatThrownBy { noKey.read("피부병", "DOG") }

        // then
        thrown.isInstanceOf(HealthNotesUnavailableException::class.java)
        confirmVerified(transport)
    }

    private fun response(status: Int, body: String): Response {
        return Response.builder()
            .request(Request.create(Request.HttpMethod.POST, "http://synthetic.invalid", mapOf(), null, StandardCharsets.UTF_8, null))
            .status(status)
            .reason("synthetic")
            .headers(mapOf("Content-Type" to listOf("application/json")))
            .body(body, StandardCharsets.UTF_8)
            .build()
    }
}
