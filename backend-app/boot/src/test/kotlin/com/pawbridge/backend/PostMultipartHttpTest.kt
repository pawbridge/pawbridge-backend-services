package com.pawbridge.backend

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.pawbridge.backend.boot.configuration.PostWriteSettings
import com.pawbridge.backend.boot.configuration.ReadDatabaseSettings
import com.pawbridge.backend.boot.web.CommonExceptionHandler
import com.zaxxer.hikari.HikariDataSource
import jakarta.servlet.http.Part
import org.apache.catalina.connector.ClientAbortException
import org.apache.tomcat.util.http.fileupload.impl.IOFileUploadException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.slf4j.LoggerFactory
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer
import org.springframework.boot.test.context.runner.WebApplicationContextRunner
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity
import org.springframework.test.json.JsonCompareMode
import org.springframework.test.web.servlet.RequestBuilder
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.multipart.MaxUploadSizeExceededException
import org.springframework.web.multipart.MultipartException
import org.springframework.web.multipart.support.StandardServletMultipartResolver
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class PostMultipartHttpTest {
    @ParameterizedTest
    @CsvSource("POST,413", "POST,500", "POST,400", "PUT,413", "PUT,500", "PUT,400")
    fun `멀티파트 파싱 실패가 주어졌을 때__핸들러 선택 전에 인증하면__토큰 없음은 거부하고 크기 초과는 413, 디스크 실패는 500, 연결 끊김은 400으로 응답한다`(
        method: String,
        expectedStatus: Int,
    ) {
        // given
        val values = F3TestInputs.values()
        val reads = ReadDatabaseSettings.fromEnvironment { name -> values[name] }
        val writes = PostWriteSettings.fromEnvironment { name -> values[name] }

        // when
        WebApplicationContextRunner()
            .withInitializer(ConfigDataApplicationContextInitializer())
            .withUserConfiguration(PawBridgeApplication::class.java)
            .withInitializer { context ->
                context.beanFactory.registerSingleton("readDatabaseSettings", reads)
                context.beanFactory.registerSingleton("postWriteSettings", writes)
            }
            .withPropertyValues("spring.config.location=classpath:/application.properties")
            .run { context ->
                assertThat(context).hasNotFailed()
                assertThat(context.getBean("multipartResolver")).isInstanceOf(StandardServletMultipartResolver::class.java)
                val mvc = MockMvcBuilders.webAppContextSetup(context.sourceApplicationContext)
                    .apply<org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder>(springSecurity())
                    .build()
                val logger = LoggerFactory.getLogger(CommonExceptionHandler::class.java) as Logger
                val logs = ListAppender<ILoggingEvent>()
                logs.start()
                logger.addAppender(logs)
                val parseCalls = AtomicInteger()
                val token = F3TestInputs.token(7, "ROLE_USER")
                val request: (String?) -> RequestBuilder = { accessToken ->
                    RequestBuilder { servletContext ->
                        val path = if (method == "POST") "/api/v1/posts" else "/api/v1/posts/42"
                        val input = object : MockHttpServletRequest(servletContext, method, path) {
                            override fun getParts(): Collection<Part> {
                                parseCalls.incrementAndGet()
                                // 톰캣이 실제로 던지는 모양. 디스크 실패만 서버 쪽 원인이다.
                                throw when (expectedStatus) {
                                    413 -> MaxUploadSizeExceededException(100L * 1024 * 1024)
                                    500 -> IOFileUploadException(PRIVATE_DETAIL, IOException(PRIVATE_DETAIL))
                                    else -> IOFileUploadException(PRIVATE_DETAIL, ClientAbortException(PRIVATE_DETAIL))
                                }
                            }
                        }
                        input.servletPath = path
                        input.contentType = "multipart/form-data; boundary=synthetic-boundary"
                        if (accessToken != null) {
                            input.addHeader("Authorization", "Bearer $accessToken")
                        }
                        input
                    }
                }
                // then
                try {
                    mvc.perform(request(null)).andExpect(status().isUnauthorized())
                    assertThat(parseCalls.get()).isZero()
                    val (errorCode, message) = when (expectedStatus) {
                        413 -> "PAYLOAD_TOO_LARGE" to "업로드할 수 있는 크기를 넘었습니다."
                        500 -> "INTERNAL_SERVER_ERROR" to "서버 내부 오류가 발생했습니다."
                        else -> "BAD_REQUEST" to "업로드 요청 형식이 올바르지 않습니다."
                    }
                    val expected = "{\"code\":$expectedStatus,\"errorCode\":\"$errorCode\",\"message\":\"$message\",\"data\":null}"
                    val result = mvc.perform(request(token))
                        .andExpect(status().`is`(expectedStatus))
                        .andExpect(content().json(expected, JsonCompareMode.STRICT))
                        .andReturn()
                    assertThat(parseCalls.get()).isOne()
                    assertThat(result.handler).isNull()
                    assertThat(result.resolvedException).isInstanceOf(MultipartException::class.java)
                    assertThat(result.response.contentAsString).doesNotContain(PRIVATE_DETAIL, token)
                    assertThat(SecurityContextHolder.getContext().authentication).isNull()
                    // 크기 초과와 연결 끊김은 서버 잘못이 아니라 오류 로그를 남기지 않는다.
                    assertThat(logs.list).hasSize(if (expectedStatus == 500) 1 else 0).allSatisfy { event ->
                        assertThat(event.throwableProxy).isNull()
                        assertThat(event.argumentArray).hasSize(1).allSatisfy { value ->
                            assertThat(value).isInstanceOf(String::class.java)
                        }
                        assertThat(event.formattedMessage).doesNotContain(PRIVATE_DETAIL, token, "Bearer ")
                    }
                    assertThat(context.getBeansOfType(HikariDataSource::class.java)).hasSize(1).allSatisfy { _, pool ->
                        assertThat(pool.hikariPoolMXBean.activeConnections).isZero()
                        assertThat(pool.hikariPoolMXBean.totalConnections).isZero()
                    }
                } finally {
                    logger.detachAppender(logs)
                    logs.stop()
                }
            }
    }

    companion object {
        private const val PRIVATE_DETAIL = "synthetic-private-multipart-detail"
    }
}
