package com.pawbridge.backend

import com.pawbridge.backend.boot.web.CommonExceptionHandler
import com.pawbridge.backend.common.error.BusinessException
import com.pawbridge.backend.common.error.BusinessExceptionTranslator
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.web.SecurityFilterChain
import org.springframework.test.context.ContextConfiguration
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.http.HttpMethod
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.ModelAttribute
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.server.ResponseStatusException

/**
 * boot 공통 어드바이스가 모듈 어드바이스가 처리하지 않은 오류를 같은 모양으로 돌려주는지 본다.
 *
 * 모듈 어드바이스는 실제 모듈 어드바이스 다수처럼 순서를 지정하지 않고, 운영처럼 공통 어드바이스보다 먼저 등록한다.
 * 운영 앱에서 공통 어드바이스가 맨 뒤에 오는지는 계약 시험(ErrorResponseContractTest)이 본다.
 */
@WebMvcTest(excludeAutoConfiguration = [UserDetailsServiceAutoConfiguration::class])
@ContextConfiguration(
    classes = [
        CommonExceptionHandlerHttpTest.Probe::class,
        CommonExceptionHandlerHttpTest.ModuleProbe::class,
        CommonExceptionHandlerHttpTest.ModuleAdvice::class,
        CommonExceptionHandlerHttpTest.OpenSecurity::class,
        CommonExceptionHandlerHttpTest.MarkerTranslation::class,
        CommonExceptionHandler::class,
    ],
)
class CommonExceptionHandlerHttpTest {
    class SampleConflict : BusinessException(409, "SAMPLE_CONFLICT", "이미 처리된 요청입니다.")

    data class Named(@field:NotBlank(message = "이름을 입력해 주세요.") val name: String?)

    data class Paging(val page: Int?)

    /** 모듈만 알아보는 기술 오류 자리. 실제로는 animal DB의 문자셋 제약 위반 같은 것이다. */
    class MarkerFailure : RuntimeException("드라이버 원문 문구")

    @Configuration
    class MarkerTranslation {
        @Bean
        fun markerTranslator(): BusinessExceptionTranslator = BusinessExceptionTranslator { failure ->
            if (failure.cause is MarkerFailure) SampleConflict() else null
        }
    }

    @RestController
    class Probe {
        @GetMapping("/probe/business")
        fun business(): String = throw SampleConflict()

        @GetMapping("/probe/required")
        fun required(@RequestParam page: Int): String = "ok $page"

        @GetMapping("/probe/number/{id}")
        fun number(@PathVariable id: Long): String = "ok $id"

        @PostMapping("/probe/body", consumes = [MediaType.APPLICATION_JSON_VALUE])
        fun body(@RequestBody body: Map<String, Any>): String = "ok ${body.size}"

        @PostMapping("/probe/valid", consumes = [MediaType.APPLICATION_JSON_VALUE])
        fun valid(@Valid @RequestBody body: Named): String = "ok ${body.name}"

        @GetMapping("/probe/paging")
        fun paging(@ModelAttribute paging: Paging): String = "ok ${paging.page}"

        @GetMapping("/probe/translated")
        fun translated(): String = throw IllegalStateException("감싼 오류", MarkerFailure())

        @GetMapping("/probe/status/{code}")
        fun status(@PathVariable code: Int): String = throw ResponseStatusException(HttpStatus.valueOf(code), "보낸 사진을 읽을 수 없습니다")

        @GetMapping("/probe/unexpected")
        fun unexpected(): String = throw IllegalStateException("회원 이메일 member@example.com 처리 실패")

        @GetMapping("/probe/denied")
        fun denied(): String = throw AccessDeniedException("denied")

        @GetMapping("/probe/unauthenticated")
        fun unauthenticated(): String = throw BadCredentialsException("bad credentials")
    }

    @RestController
    class ModuleProbe {
        @GetMapping("/module/invalid")
        fun invalid(): String = throw IllegalArgumentException("모듈 문구")

        @GetMapping("/module/unexpected")
        fun unexpected(): String = throw IllegalStateException("모듈 밖 오류")
    }

    @RestControllerAdvice(assignableTypes = [ModuleProbe::class])
    class ModuleAdvice {
        @ExceptionHandler(IllegalArgumentException::class)
        fun invalid(failure: IllegalArgumentException): ResponseEntity<Map<String, String?>> =
            ResponseEntity.badRequest().body(mapOf("message" to failure.message))
    }

    @Configuration
    class OpenSecurity {
        @Bean
        fun openChain(http: HttpSecurity): SecurityFilterChain =
            http.csrf { it.disable() }.authorizeHttpRequests { it.anyRequest().permitAll() }.build()
    }

    @Autowired
    lateinit var mvc: MockMvc

    @Test
    fun `업무 예외일 때__요청하면__예외가 정한 상태와 코드와 문구로 응답한다`() {
        mvc.perform(get("/probe/business"))
            .andExpect(status().isConflict())
            .andExpect(
                content().json(
                    """{"code":409,"errorCode":"SAMPLE_CONFLICT","message":"이미 처리된 요청입니다.","data":null}""",
                    true,
                ),
            )
    }

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource(
        delimiter = '|',
        value = [
            "GET    | /probe/required      |                  |                  | 400 | BAD_REQUEST            | 필수 요청 파라미터 'page'(이)가 누락되었습니다.",
            "GET    | /probe/number/abc    |                  |                  | 400 | BAD_REQUEST            | 요청 값 'id'의 형식이 올바르지 않습니다.",
            "POST   | /probe/body          | application/json | {                | 400 | BAD_REQUEST            | 요청 본문 형식이 올바르지 않습니다.",
            "POST   | /probe/valid         | application/json | '{\"name\":\"\"}' | 400 | BAD_REQUEST            | 'name: 이름을 입력해 주세요.'",
            "GET    | /probe/paging?page=x |                  |                  | 400 | BAD_REQUEST            | '요청 값이 올바르지 않습니다: page'",
            "POST   | /probe/body          | text/plain       | x                | 415 | UNSUPPORTED_MEDIA_TYPE | 지원하지 않는 요청 형식입니다.",
            "DELETE | /probe/number/1      |                  |                  | 405 | METHOD_NOT_ALLOWED     | 지원하지 않는 요청 방식입니다.",
            "GET    | /probe/missing-route |                  |                  | 404 | NOT_FOUND              | 요청한 주소를 찾을 수 없습니다.",
            "GET    | /probe/status/400    |                  |                  | 400 | BAD_REQUEST            | 보낸 사진을 읽을 수 없습니다",
            "GET    | /probe/status/503    |                  |                  | 503 | SERVICE_UNAVAILABLE    | 서버 내부 오류가 발생했습니다.",
        ],
    )
    fun `Spring이 요청을 거절했을 때__요청하면__한국어 문구와 같은 모양으로 응답한다`(
        method: String,
        path: String,
        contentType: String?,
        body: String?,
        code: Int,
        errorCode: String,
        message: String,
    ) {
        // given
        val call = request(HttpMethod.valueOf(method), path)
        if (contentType != null) {
            call.contentType(contentType).content(body ?: "")
        }

        // when
        val result = mvc.perform(call)

        // then
        result
            .andExpect(status().`is`(code))
            .andExpect(
                content().json(
                    """{"code":$code,"errorCode":"$errorCode","message":"${message.replace("\"", "\\\"")}","data":null}""",
                    true,
                ),
            )
    }

    @Test
    fun `지원하지 않는 요청 방식일 때__요청하면__허용 방식 헤더를 함께 보낸다`() {
        mvc.perform(request(HttpMethod.DELETE, "/probe/number/1"))
            .andExpect(status().isMethodNotAllowed())
            .andExpect(header().string("Allow", "GET"))
    }

    @Test
    fun `예상하지 못한 오류일 때__요청하면__500으로 응답하고 예외 문구는 싣지 않는다`() {
        mvc.perform(get("/probe/unexpected"))
            .andExpect(status().isInternalServerError())
            .andExpect(
                content().json(
                    """{"code":500,"errorCode":"INTERNAL_SERVER_ERROR","message":"서버 내부 오류가 발생했습니다.","data":null}""",
                    true,
                ),
            )
    }

    @Test
    fun `모듈이 등록한 변환 규칙에 맞는 오류일 때__요청하면__500 대신 규칙이 정한 업무 오류로 응답한다`() {
        mvc.perform(get("/probe/translated"))
            .andExpect(status().isConflict())
            .andExpect(
                content().json(
                    """{"code":409,"errorCode":"SAMPLE_CONFLICT","message":"이미 처리된 요청입니다.","data":null}""",
                    true,
                ),
            )
    }

    @Test
    fun `모듈 어드바이스가 있을 때__요청하면__모듈이 처리한 오류는 모듈이, 나머지는 공통 어드바이스가 응답한다`() {
        mvc.perform(get("/module/invalid"))
            .andExpect(status().isBadRequest())
            .andExpect(content().json("""{"message":"모듈 문구"}""", true))
        mvc.perform(get("/module/unexpected"))
            .andExpect(status().isInternalServerError())
            .andExpect(
                content().json(
                    """{"code":500,"errorCode":"INTERNAL_SERVER_ERROR","message":"서버 내부 오류가 발생했습니다.","data":null}""",
                    true,
                ),
            )
    }

    @ParameterizedTest
    @CsvSource("/probe/denied", "/probe/unauthenticated")
    fun `보안 예외일 때__요청하면__가로채지 않아 보안 설정대로 403이 된다`(path: String) {
        mvc.perform(get(path)).andExpect(status().isForbidden())
    }
}
