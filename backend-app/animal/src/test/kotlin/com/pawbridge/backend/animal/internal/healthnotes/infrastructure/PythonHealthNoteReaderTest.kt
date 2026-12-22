package com.pawbridge.backend.animal.internal.healthnotes.infrastructure

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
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
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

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
    fun `네 건을 읽는 중일 때__한 건을 더 읽으면__파이썬을 부르지 않고 이용 불가로 끝나고 자리가 나면 다시 읽는다`() {
        // given
        val entered = CountDownLatch(4)
        val release = CountDownLatch(1)
        every { transport.execute(any(), any()) } answers {
            entered.countDown()
            release.await(10, TimeUnit.SECONDS)
            response(200, "[]")
        }
        val threads = Executors.newFixedThreadPool(4)
        val running = (1..4).map { threads.submit<List<HealthExpression>> { reader.read("피부병", "DOG") } }
        assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue()

        // when
        val thrown = assertThatThrownBy {
            assertTimeoutPreemptively(Duration.ofSeconds(2)) { reader.read("피부병", "DOG") }
        }

        // then
        try {
            thrown.isInstanceOf(HealthNotesUnavailableException::class.java)
            verify(exactly = 4) { transport.execute(any(), any()) }
        } finally {
            release.countDown()
            threads.shutdown()
        }
        running.forEach { assertThat(it.get(10, TimeUnit.SECONDS)).isEmpty() }
        assertThat(reader.read("피부병", "DOG")).isEmpty()
    }

    @Test
    fun `실패가 이어질 때__다시 읽으면__자리를 잃지 않고 매번 파이썬을 부른다`() {
        // given
        every { transport.execute(any(), any()) } throws IOException("synthetic")

        // when
        repeat(6) { assertThatThrownBy { reader.read("피부병", "DOG") } }

        // then
        verify(exactly = 6) { transport.execute(any(), any()) }
    }

    @Test
    fun `파이썬이 실패를 돌려줄 때__읽으면__상태 코드만 기록하고 키와 원문은 남기지 않는다`() {
        // given
        val log = LoggerFactory.getLogger(PythonHealthNoteReader::class.java) as Logger
        val records = ListAppender<ILoggingEvent>().apply { start() }
        log.addAppender(records)
        every { transport.execute(any(), any()) } answers { response(401, "synthetic-test-key private body") }

        // when
        try {
            assertThatThrownBy { reader.read("private notice", "DOG") }
        } finally {
            log.detachAppender(records)
        }

        // then
        val record = records.list.single()
        assertThat(record.formattedMessage).contains("401").doesNotContain("synthetic-test-key", "private")
        assertThat(record.throwableProxy).isNull()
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
