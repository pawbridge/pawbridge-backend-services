package com.pawbridge.backend.animal.internal.healthnotes.infrastructure

import com.fasterxml.jackson.core.type.TypeReference
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.pawbridge.backend.animal.internal.healthnotes.application.HealthExpression
import com.pawbridge.backend.animal.internal.healthnotes.application.HealthNoteReader
import com.pawbridge.backend.animal.internal.healthnotes.application.HealthNotesUnavailableException
import feign.Client
import feign.Feign
import feign.FeignException
import feign.Headers
import feign.Logger
import feign.Param
import feign.Request
import feign.RequestLine
import feign.Retryer
import feign.codec.Decoder
import feign.codec.Encoder
import org.slf4j.LoggerFactory
import java.nio.charset.StandardCharsets
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** 파이썬 챗봇 서비스의 규칙 검색(`/internal/chatbot/health-notes`)을 부른다. LLM을 거치지 않아 짧게 기다린다. */
class PythonHealthNoteReader(
    baseUrl: String,
    private val internalKey: String,
    mapper: ObjectMapper,
    client: Client,
) : HealthNoteReader {
    private val endpoint: Endpoint
    private val permits = Semaphore(MAX_CONCURRENT)

    init {
        // 파이썬이 칸을 더해도(예: basis) 읽을 수 있게 모르는 칸은 넘긴다.
        val reader = mapper.readerFor(object : TypeReference<List<@JvmSuppressWildcards HealthExpression>>() {})
            .without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        endpoint = Feign.builder().client(client)
            .options(Request.Options(2, TimeUnit.SECONDS, 3, TimeUnit.SECONDS, false))
            .retryer(Retryer.NEVER_RETRY).logLevel(Logger.Level.NONE)
            .encoder(Encoder { body, _, template -> template.body(mapper.writeValueAsBytes(body), StandardCharsets.UTF_8) })
            .decoder(Decoder { response, _ -> response.body().asInputStream().use { reader.readValue<List<HealthExpression?>>(it) } })
            .target(Endpoint::class.java, baseUrl)
    }

    override fun read(notice: String, species: String): List<HealthExpression> {
        if (internalKey.isBlank()) {
            throw HealthNotesUnavailableException()
        }
        if (!permits.tryAcquire()) {
            log.warn("공고 건강 표현 읽기 거절 - 동시 호출 {}건 초과", MAX_CONCURRENT)
            throw HealthNotesUnavailableException()
        }
        val expressions = try {
            endpoint.read(internalKey, Body(notice, species))
        } catch (failure: Exception) {
            // Feign 실패에는 키, 주소, 응답 본문이 담길 수 있어 종류와 상태 코드만 남긴다.
            log.warn(
                "공고 건강 표현 읽기 실패 - 예외 종류: {}, 상태 코드: {}",
                failure.javaClass.simpleName, (failure as? FeignException)?.status(),
            )
            throw HealthNotesUnavailableException()
        } finally {
            permits.release()
        }
        if (expressions == null || expressions.any { it == null }) {
            throw HealthNotesUnavailableException()
        }
        return expressions.filterNotNull()
    }

    private companion object {
        // 파이썬은 연결을 16개까지만 받고 챗봇도 같은 연결을 쓴다. 공개 조회가 몰려도 챗봇 몫이 남게 묶는다.
        const val MAX_CONCURRENT = 4
        val log: org.slf4j.Logger = LoggerFactory.getLogger(PythonHealthNoteReader::class.java)
    }

    @JvmRecord
    data class Body(val notice: String, val species: String)

    interface Endpoint {
        @RequestLine("POST /internal/chatbot/health-notes")
        @Headers("X-Internal-Api-Key: {key}", "Content-Type: application/json")
        fun read(@Param("key") key: String, body: Body): List<HealthExpression?>?
    }
}
