package com.pawbridge.backend.contract

import com.fasterxml.jackson.databind.JsonNode
import com.pawbridge.backend.boot.web.CommonExceptionHandler
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.ObjectNode
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.core.DefaultParameterNameDiscoverer
import org.springframework.core.MethodParameter
import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.ModelAttribute
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.method.HandlerMethod
import org.springframework.web.multipart.MultipartFile
import org.springframework.web.servlet.HandlerExceptionResolver
import org.springframework.web.servlet.handler.HandlerExceptionResolverComposite
import org.springframework.web.servlet.mvc.method.RequestMappingInfo
import org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping

/**
 * 모든 공개 API의 오류 응답(상태 코드와 본문)을 기록 파일과 비교한다.
 *
 * 예외 처리 어드바이스를 정리하는 동안 응답이 바뀌면 이 시험이 바뀐 요청을 모두 보여 준다. 의도한 변경이면
 * `-PupdateErrorResponses`로 기록 파일을 다시 써서 PR에서 그 차이를 검토한다.
 *
 * 요청 목록은 손으로 쓰지 않고 등록된 API([RequestMappingHandlerMapping])에서 만든다. 그래서 API가 새로 생기면
 * 기록 파일에 새 줄이 생겨 시험이 실패하고, 그 응답을 검토하게 된다. API마다 보내는 요청:
 * - 기본: 경로 값은 형식에 맞지만 없는 값(숫자 999999999, UUID 0, 글자 contract-missing), 쿼리와 본문 없음
 * - 경로 값 형식 오류: 숫자나 UUID 경로 값에 `abc`
 * - 쿼리 값 형식 오류: 글자가 아닌 `@RequestParam`과 `@ModelAttribute` 칸에 모두 `abc`
 * - 본문 깨짐: `@RequestBody`에 `{`
 *
 * 모든 요청은 관리자 토큰으로 보낸다(역할 검사를 지나 오류 처리까지 닿게). 본문이 없거나 깨진 요청만 보내므로
 * 외부 서비스(결제, 챗봇, 영상) 호출까지 가지 않는다. 쓰기 API도 없는 값이나 깨진 본문이라 아무것도 바꾸지 않으며,
 * 바뀐 행이 있어도 [ApiContractTestBase]가 시험 뒤 되돌린다. 응답을 열어 두는 SSE(`text/event-stream`)와
 * 매개변수 없는 쓰기 API(로그아웃, 방문 기록, 채팅 입장권 같은 동작 실행)는 기본 요청을 보내지 않는다.
 */
class ErrorResponseContractTest : AllRoutesContractTestBase() {
    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private lateinit var mapping: RequestMappingHandlerMapping

    @Autowired
    @Qualifier("handlerExceptionResolver")
    private lateinit var resolvers: HandlerExceptionResolver

    @Test
    fun `운영 앱 구성일 때__어드바이스 순서를 보면__모든 예외를 받는 공통 어드바이스가 맨 뒤다`() {
        // given: 순서를 지정하지 않은 모듈 어드바이스와 공통 어드바이스는 순서 값이 같아 등록 순서로 갈린다.
        val resolver = (resolvers as HandlerExceptionResolverComposite).exceptionResolvers
            .filterIsInstance<ExceptionHandlerExceptionResolver>()
            .single()

        // when: Spring이 예외를 처리할 때 어드바이스를 보는 순서
        val advices = resolver.exceptionHandlerAdviceCache.keys.map { it.beanType }

        // then
        assertThat(advices.last()).isEqualTo(CommonExceptionHandler::class.java)
        assertThat(advices.count { it == CommonExceptionHandler::class.java }).isEqualTo(1)
    }

    @Test
    fun `등록된 모든 API에 오류 요청을 보내면__상태 코드와 본문이 기록 파일과 같다`() {
        // given
        seedUser(ADMIN_ID, "오류기록관리자", role = "ROLE_ADMIN")
        val token = accessToken(ADMIN_ID, "ROLE_ADMIN")
        val probes = mapping.handlerMethods.entries
            .flatMap { (info, method) -> probesFor(info, method) }
            .sortedBy { it.key }

        // when
        val actual = JsonNodeFactory.instance.objectNode()
        for (probe in probes) {
            val reply = call(probe.method, probe.path, token = token, body = probe.body, contentType = probe.contentType)
            actual.set<JsonNode>(probe.key, record(probe, reply))
        }

        // then
        if (System.getProperty(UPDATE_PROPERTY).toBoolean()) {
            Files.createDirectories(RECORD.parent)
            Files.writeString(RECORD, WRITER.writeValueAsString(actual) + "\n")
            return
        }
        assertThat(Files.exists(RECORD)).`as`("기록 파일이 없다. -PupdateErrorResponses로 처음 기록을 만든다").isTrue()
        val expected = MAPPER.readTree(Files.readString(RECORD))
        val differences = differences(expected, actual)
        assertThat(differences)
            .`as`("오류 응답이 기록과 다르다(%d건). 의도한 변경이면 -PupdateErrorResponses로 다시 기록한다", differences.size)
            .isEmpty()
    }

    private class Probe(
        val key: String,
        val method: String,
        val path: String,
        val body: ByteArray? = null,
        val contentType: String? = null,
    )

    private fun probesFor(info: RequestMappingInfo, handler: HandlerMethod): List<Probe> {
        val patterns = info.pathPatternsCondition?.patternValues ?: return emptyList()
        if (patterns.any { it == "/error" }) {
            return emptyList()
        }
        if (info.producesCondition.producibleMediaTypes.contains(MediaType.TEXT_EVENT_STREAM)) {
            return emptyList()
        }
        val parameters = handler.methodParameters.toList().onEach { it.initParameterNameDiscovery(NAMES) }
        val pathParameters = parameters.filter { it.hasParameterAnnotation(PathVariable::class.java) }
        val bodyParameter = parameters.firstOrNull { it.hasParameterAnnotation(RequestBody::class.java) }
        val takesInput = pathParameters.isNotEmpty() || bodyParameter != null ||
            parameters.any { it.hasParameterAnnotation(RequestParam::class.java) || it.hasParameterAnnotation(RequestPart::class.java) } ||
            parameters.any { it.hasParameterAnnotation(ModelAttribute::class.java) }
        val probes = mutableListOf<Probe>()
        for (httpMethod in info.methodsCondition.methods.map { it.name }.ifEmpty { listOf("GET") }) {
            for (pattern in patterns) {
                val variables = variables(pattern).map { it.name }
                val types = variables.associateWith { name -> pathType(name, variables, pathParameters) }
                val missingPath = fill(pattern) { name -> missingValue(types[name]) }
                val label = "$httpMethod $pattern"
                if (httpMethod == "GET" || takesInput) {
                    probes += Probe("$label | 기본", httpMethod, missingPath)
                }
                if (types.values.any { it != null && isTyped(it) }) {
                    val badPath = fill(pattern) { name -> if (types[name]?.let(::isTyped) == true) BAD else missingValue(types[name]) }
                    probes += Probe("$label | 경로 값 형식 오류", httpMethod, badPath)
                }
                val typedQuery = typedQueryNames(parameters)
                if (typedQuery.isNotEmpty()) {
                    val query = typedQuery.joinToString("&") { "$it=$BAD" }
                    probes += Probe("$label | 쿼리 값 형식 오류", httpMethod, "$missingPath?$query")
                }
                if (bodyParameter != null) {
                    probes += Probe("$label | 본문 깨짐", httpMethod, missingPath, BROKEN_JSON, MediaType.APPLICATION_JSON_VALUE)
                }
            }
        }
        return probes
    }

    private fun pathType(name: String, order: List<String>, parameters: List<MethodParameter>): Class<*>? {
        val byName = parameters.firstOrNull { parameter ->
            val annotation = parameter.getParameterAnnotation(PathVariable::class.java)!!
            val declared = annotation.name.ifEmpty { annotation.value }
            (declared.ifEmpty { parameter.parameterName }) == name
        }
        return (byName ?: parameters.getOrNull(order.indexOf(name)))?.parameterType
    }

    /** 글자가 아닌 쿼리 칸: `@RequestParam`과 `@ModelAttribute` 객체의 칸 중 숫자, 열거형, 날짜, UUID, 참거짓, 목록. */
    private fun typedQueryNames(parameters: List<MethodParameter>): List<String> {
        val names = mutableListOf<String>()
        for (parameter in parameters) {
            val requestParam = parameter.getParameterAnnotation(RequestParam::class.java)
            if (requestParam != null && isTyped(parameter.parameterType)) {
                names += requestParam.name.ifEmpty { requestParam.value }.ifEmpty { parameter.parameterName!! }
            }
            if (parameter.hasParameterAnnotation(ModelAttribute::class.java)) {
                names += parameter.parameterType.declaredFields
                    .filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) && isTyped(it.type) }
                    .map { it.name }
            }
        }
        return names.distinct().sorted()
    }

    private fun isTyped(type: Class<*>): Boolean {
        if (type == String::class.java || MultipartFile::class.java.isAssignableFrom(type) || type.isArray) {
            return false
        }
        return type.isPrimitive || Number::class.java.isAssignableFrom(type) || type.isEnum ||
            type == LocalDate::class.java || type == UUID::class.java || type == java.lang.Boolean::class.java ||
            List::class.java.isAssignableFrom(type)
    }

    private fun missingValue(type: Class<*>?): String = when {
        type == null || type == String::class.java -> "contract-missing"
        type == UUID::class.java -> "00000000-0000-0000-0000-000000000000"
        else -> "999999999"
    }

    private class Variable(val name: String, val start: Int, val end: Int)

    /** 경로 규칙의 변수 자리. `{room:[0-9a-f-]{36}}`처럼 정규식 안의 중괄호도 깊이를 세어 한 자리로 읽는다. */
    private fun variables(pattern: String): List<Variable> {
        val found = mutableListOf<Variable>()
        var index = 0
        while (index < pattern.length) {
            if (pattern[index] != '{') {
                index++
                continue
            }
            var depth = 0
            var end = index
            while (end < pattern.length) {
                if (pattern[end] == '{') depth++
                if (pattern[end] == '}') depth--
                if (depth == 0) break
                end++
            }
            val inside = pattern.substring(index + 1, end)
            found += Variable(inside.substringBefore(':'), index, end + 1)
            index = end + 1
        }
        return found
    }

    private fun fill(pattern: String, value: (String) -> String): String {
        val result = StringBuilder()
        var last = 0
        for (variable in variables(pattern)) {
            result.append(pattern, last, variable.start).append(value(variable.name))
            last = variable.end
        }
        return result.append(pattern.substring(last)).toString()
    }

    /**
     * 기록 한 줄: 보낸 요청, 상태 코드, 오류 본문. 성공 응답(2xx, 3xx)은 상태 코드만 남긴다. 목적이 오류 응답이고,
     * 성공 본문까지 남기면 정상 응답에 칸 하나가 늘어도 이 시험이 깨진다. 시각처럼 매번 바뀌는 칸은 가린다.
     */
    private fun record(probe: Probe, reply: Reply): ObjectNode {
        val node = JsonNodeFactory.instance.objectNode()
        node.put("request", probe.method + " " + probe.path + if (probe.body != null) " body=" + String(probe.body) else "")
        node.put("status", reply.status)
        if (reply.status < ERROR_STATUS) {
            return node
        }
        val json = runCatching { MAPPER.readTree(reply.text) }.getOrNull()
        if (json != null && (json.isObject || json.isArray)) {
            node.set<JsonNode>("body", masked(json))
        } else {
            node.put("text", reply.text.take(TEXT_LIMIT))
        }
        return node
    }

    private fun masked(node: JsonNode): JsonNode {
        if (node is ObjectNode) {
            val copy = node.deepCopy()
            for (name in VOLATILE_FIELDS) {
                if (copy.has(name)) {
                    copy.put(name, "<가변>")
                }
            }
            return copy
        }
        return node
    }

    private fun differences(expected: JsonNode, actual: JsonNode): List<String> {
        val keys = (expected.fieldNames().asSequence() + actual.fieldNames().asSequence()).toSortedSet()
        return keys.mapNotNull { key ->
            val before = expected.get(key)
            val after = actual.get(key)
            when {
                before == after -> null
                before == null -> "새 요청 $key: $after"
                after == null -> "없어진 요청 $key: $before"
                else -> "$key\n  기록: $before\n  지금: $after"
            }
        }
    }

    private companion object {
        const val ADMIN_ID = 990_001L
        const val BAD = "abc"
        const val TEXT_LIMIT = 300
        const val ERROR_STATUS = 400
        const val UPDATE_PROPERTY = "pawbridge.contract.update-error-responses"
        val BROKEN_JSON = "{".toByteArray()
        val VOLATILE_FIELDS = listOf("timestamp", "traceId", "requestId")
        val NAMES = DefaultParameterNameDiscoverer()
        val RECORD: Path = Path.of("src/contractTest/resources/error-responses.json")
        val MAPPER = ObjectMapper()
        val WRITER = ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT, SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .writerWithDefaultPrettyPrinter()
    }
}
