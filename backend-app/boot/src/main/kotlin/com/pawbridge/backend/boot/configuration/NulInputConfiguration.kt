package com.pawbridge.backend.boot.configuration

import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.databind.DeserializationContext
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.deser.std.StdScalarDeserializer
import com.fasterxml.jackson.databind.deser.std.StringDeserializer
import com.fasterxml.jackson.databind.exc.MismatchedInputException
import com.fasterxml.jackson.databind.module.SimpleModule
import jakarta.servlet.http.HttpServletRequest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.MediaType
import org.springframework.http.converter.HttpMessageConverter
import org.springframework.http.converter.json.AbstractJackson2HttpMessageConverter
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter
import org.springframework.security.web.firewall.RequestRejectedException
import org.springframework.security.web.firewall.StrictHttpFirewall
import org.springframework.web.multipart.MultipartHttpServletRequest
import org.springframework.web.multipart.support.StandardServletMultipartResolver
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer

/**
 * 요청 글자에 든 NUL(U+0000)을 API 코드에 닿기 전에 거절한다.
 *
 * PostgreSQL은 NUL을 저장하지도 비교하지도 못한다. 그대로 두면 누구나 부를 수 있는 검색에서도 DB 오류가 나 500과
 * 경보가 된다. API마다 검사하면 새 API에서 빠지므로 값이 들어오는 입구 세 곳에서 막고 400으로 답한다. 모든 API가 그런지는
 * 계약 시험(`ErrorResponseContractTest`)이 확인한다.
 *
 * 이 세 곳을 지나지 않는 입력: 경로의 NUL은 톰캣과 방화벽이, WebSocket 채팅 본문은 채팅 코드가, 필터가 직접 읽는 로그인
 * 본문은 로그인 조회가 막는다.
 */
@Configuration(proxyBeanMethods = false)
class NulInputConfiguration : WebMvcConfigurer {
    /** 쿼리와 폼 값. 나머지 규칙은 Spring Security 기본값 그대로다. */
    @Bean
    fun httpFirewall(): StrictHttpFirewall {
        val firewall = StrictHttpFirewall()
        firewall.setAllowedParameterValues { value -> value == null || NUL !in value }
        return firewall
    }

    /**
     * 올린 파일의 이름. 확장자가 저장소 키와 사진 주소에 그대로 들어간다. 이름 가운데의 NUL은 톰캣이 거절하지만 끝의
     * NUL은 통과한다. 나머지 동작은 Spring Boot가 등록하던 것과 같다.
     */
    @Bean
    fun multipartResolver(): StandardServletMultipartResolver = object : StandardServletMultipartResolver() {
        override fun resolveMultipart(request: HttpServletRequest): MultipartHttpServletRequest {
            val resolved = super.resolveMultipart(request)
            if (resolved.multiFileMap.values.flatten().any { NUL in it.originalFilename.orEmpty() }) {
                throw RequestRejectedException("NUL character in an uploaded file name")
            }
            return resolved
        }
    }

    /**
     * JSON 본문. 공용 `ObjectMapper`는 DB 값과 외부 응답도 읽으므로 고치지 않고, 요청을 읽기만 하는 변환기를 기존
     * 변환기 앞에 둔다. 응답은 기존 변환기가 그대로 쓴다.
     *
     * 간접 의존성 때문에 Spring Boot가 등록하는 YAML 변환기는 이 검사를 피하는 길이 된다. 이 API는 JSON만 쓰므로 JSON이
     * 아닌 Jackson 변환기는 뺀다. 그런 본문은 415가 된다.
     */
    override fun extendMessageConverters(converters: MutableList<HttpMessageConverter<*>>) {
        converters.removeIf { it is AbstractJackson2HttpMessageConverter && it !is MappingJackson2HttpMessageConverter }
        val index = converters.indexOfFirst { it is MappingJackson2HttpMessageConverter }
        if (index >= 0) {
            val mapper = (converters[index] as MappingJackson2HttpMessageConverter).objectMapper
            converters.add(index, NulRejectingReader(mapper))
        }
    }

    private class NulRejectingReader(mapper: ObjectMapper) : MappingJackson2HttpMessageConverter(
        mapper.copy().registerModule(
            SimpleModule("nul-input").addDeserializer(String::class.java, NulRejectingDeserializer()),
        ),
    ) {
        override fun canWrite(clazz: Class<*>, mediaType: MediaType?): Boolean = false
    }

    private class NulRejectingDeserializer : StdScalarDeserializer<String>(String::class.java) {
        override fun deserialize(parser: JsonParser, context: DeserializationContext): String? {
            val text = StringDeserializer.instance.deserialize(parser, context)
            if (text != null && NUL in text) {
                throw NulInJsonException(parser)
            }
            return text
        }
    }

    private companion object {
        private const val NUL = '\u0000'
    }
}

/** JSON 본문의 글자에 NUL이 있다. 형식 오류와 다른 문구로 답하려고 구분한다. */
class NulInJsonException(parser: JsonParser) :
    MismatchedInputException(parser, "NUL character in a JSON string", String::class.java)
