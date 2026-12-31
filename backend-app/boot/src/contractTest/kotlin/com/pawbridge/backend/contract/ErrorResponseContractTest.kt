package com.pawbridge.backend.contract

import com.fasterxml.jackson.databind.JavaType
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
import org.springframework.http.converter.json.AbstractJackson2HttpMessageConverter
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter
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
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter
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

    @Autowired
    private lateinit var converters: RequestMappingHandlerAdapter

    @Autowired
    private lateinit var sharedMapper: ObjectMapper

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

    @Test
    fun `등록된 모든 API의 입력 칸에 NUL을 보내면__400과 문자 안내로 거절한다`() {
        // given: PostgreSQL은 NUL을 저장하지도 비교하지도 못해, DB까지 가면 500과 경보가 된다.
        seedUser(ADMIN_ID, "오류기록관리자", role = "ROLE_ADMIN")
        val token = accessToken(ADMIN_ID, "ROLE_ADMIN")
        val probes = mapping.handlerMethods.entries.flatMap { (info, method) -> nulProbesFor(info, method) } +
            Probe("정렬 값", "GET", "/api/v1/shelters?sort=$NUL_IN_QUERY") +
            Probe("파라미터 이름", "GET", "/api/v1/animals?$NUL_IN_QUERY=1")

        // when
        val accepted = probes.mapNotNull { probe ->
            val reply = call(probe.method, probe.path, token = token, body = probe.body, contentType = probe.contentType)
            "${probe.key}: ${reply.status} ${reply.text.take(TEXT_LIMIT)}".takeUnless { reply.status == 400 && NUL_MESSAGE in it }
        }

        // then
        assertThat(probes.map { it.key }).contains(
            "GET /api/v1/shelters | keyword",
            "POST /api/v1/payments/confirm | {\"orderId\":\"a\\u0000\"}",
            "POST /api/v1/posts | title",
            "POST /api/v1/reports | report {\"region\":\"a\\u0000\"}",
        )
        assertThat(accepted).`as`("NUL을 거절하지 않은 입력(보낸 %d건 중 %d건)", probes.size, accepted.size).isEmpty()
    }

    @Test
    fun `JSON이 아닌 형식일 때__본문을 보내면__NUL 검사를 피해 읽지 않고 415로 거절한다`() {
        // given: 간접 의존성 때문에 Spring Boot가 YAML 본문을 읽는 변환기를 자동으로 등록한다.
        seedUser(ADMIN_ID, "오류기록관리자", role = "ROLE_ADMIN")
        val yaml = "name: \"a\\0\"".toByteArray()

        // when
        val reply = call(
            "POST", "/api/v1/option-groups", accessToken(ADMIN_ID, "ROLE_ADMIN"), body = yaml, contentType = "application/yaml",
        )

        // then: 요청뿐 아니라 등록된 변환기도 봐서, 다른 형식의 Jackson 변환기가 새로 끼어들면 알아챈다.
        assertThat(reply.status).isEqualTo(415)
        assertThat(converters.messageConverters.filterIsInstance<AbstractJackson2HttpMessageConverter>())
            .isNotEmpty().allMatch { it is MappingJackson2HttpMessageConverter }
    }

    @Test
    fun `업로드 요청이 깨졌을 때__로그인 없이 보내면__400으로 거절하고 오류 로그를 남기지 않는다`() {
        // given: 업로드 형식은 컨트롤러를 고르기 전에 읽으므로, 업로드를 받지 않는 공개 API에서도 실패한다.
        val file = "--nul\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.png\"\r\n\r\nabc\r\n"
        val broken = mapOf(
            "끝 표시 없음" to file,
            "머리글 중간에서 끊김" to "--nul\r\nContent-Disposition: form-da",
            "파일이 너무 많음" to file.repeat(60) + "--nul--\r\n",
            "이름의 퍼센트 표기 오류" to file.replace("filename=\"a.png\"", "filename*=UTF-8''%ZZ") + "--nul--\r\n",
        ).map { (key, body) -> Probe(key, "POST", "/api/v1/chat/messages", body.toByteArray(), "multipart/form-data; boundary=nul") } +
            Probe("경계 표시 없음", "POST", "/api/v1/chat/messages", file.toByteArray(), "multipart/form-data")

        // when
        val (replies, log) = capturingLogs {
            broken.associate { it.key to call(it.method, it.path, body = it.body, contentType = it.contentType) }
        }

        // then
        assertThat(replies.mapValues { (_, reply) -> reply.status to reply.text }.values)
            .allSatisfy { (status, text) ->
                assertThat(status).isEqualTo(400)
                assertThat(text).contains("\"errorCode\":\"BAD_REQUEST\"", "업로드 요청 형식이 올바르지 않습니다.")
            }
        assertThat(log).isBlank()
    }

    @Test
    fun `파일 이름에 NUL이 들었을 때__게시글을 올리면__저장소에 보내기 전에 400과 문자 안내로 거절한다`() {
        // given: 이름 가운데의 NUL은 톰캣이 거절하지만, 끝의 NUL은 통과해 저장소 키와 사진 주소에 들어간다.
        seedUser(ADMIN_ID, "오류기록관리자", role = "ROLE_ADMIN")
        val token = accessToken(ADMIN_ID, "ROLE_ADMIN")
        val fields = mapOf("title" to "제목", "content" to "본문", "boardType" to "COMMUNICATION")
            .map { (name, value) -> "--nul\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n" }
            .joinToString("")
        val names = listOf("filename*=UTF-8''a%00b.png", "filename*=UTF-8''a.png%00", "filename=\"a.png$NUL\"")

        // when
        val (replies, log) = capturingLogs {
            names.map { name ->
                val file = "--nul\r\nContent-Disposition: form-data; name=\"files\"; $name\r\nContent-Type: image/png\r\n\r\nabc\r\n--nul--\r\n"
                call("POST", "/api/v1/posts", token, body = (fields + file).toByteArray(), contentType = "multipart/form-data; boundary=nul")
            }
        }

        // then
        assertThat(replies.map { it.status }).containsOnly(400)
        assertThat(replies.map { it.text }).allSatisfy { assertThat(it).contains(NUL_MESSAGE) }
        assertThat(ContractFakeS3.requests()).isEmpty()
        assertThat(log).isBlank()
    }

    @Test
    fun `이메일에 NUL이 들었을 때__로그인하면__없는 계정과 같은 401이고 오류 로그를 남기지 않는다`() {
        // given: 로그인은 보안 필터가 본문을 직접 읽어 위의 공통 거절을 지나지 않는다.
        val unknown = postJson("/api/v1/auth/login", """{"email":"none@fixture.invalid","password":"x"}""")

        // when
        val (reply, log) = capturingLogs {
            postJson("/api/v1/auth/login", """{"email":"a\u0000@fixture.invalid","password":"x"}""")
        }

        // then
        assertThat(unknown.status).isEqualTo(401)
        assertThat(reply.status to reply.text).isEqualTo(unknown.status to unknown.text)
        assertThat(log).isBlank()
    }

    @Test
    fun `외부 응답과 DB 값을 읽는 공용 변환기일 때__NUL이 든 JSON을 읽으면__요청 본문과 달리 거절하지 않는다`() {
        assertThat(sharedMapper.readValue("\"a\\u0000\"", String::class.java)).hasSize(2)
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

    /** 쿼리, 폼, 본문 칸마다 그 칸에만 NUL을 넣은 요청 하나. 경로의 NUL은 서버가 먼저 거절해 뺀다. */
    private fun nulProbesFor(info: RequestMappingInfo, handler: HandlerMethod): List<Probe> {
        val pattern = info.pathPatternsCondition?.patternValues?.singleOrNull { it != "/error" } ?: return emptyList()
        val httpMethod = info.methodsCondition.methods.single().name
        val parameters = handler.methodParameters.toList().onEach { it.initParameterNameDiscovery(NAMES) }
        val pathParameters = parameters.filter { it.hasParameterAnnotation(PathVariable::class.java) }
        val variables = variables(pattern).map { it.name }
        val path = fill(pattern) { name -> missingValue(pathType(name, variables, pathParameters)) }
        val label = "$httpMethod $pattern"
        val multipart = info.consumesCondition.consumableMediaTypes.any { it.type == "multipart" }
        val names = valueNames(parameters)
        val dates = valueNames(parameters.filter { it.parameterType == LocalDate::class.java })
        return names.map { name ->
            // 앞선 필수 칸이 없으면 누락 오류가 먼저 나므로, 폼은 나머지 칸을, 쿼리는 나머지 날짜 칸을 채워 보낸다.
            if (multipart) {
                formProbe("$label | $name", httpMethod, path, names.map { FormPart(it, "text/plain", if (it == name) "a$NUL" else "a") })
            } else {
                val query = (dates - name).map { "$it=2026-01-01" } + "$name=$NUL_IN_QUERY"
                Probe("$label | $name", httpMethod, "$path?${query.joinToString("&")}")
            }
        } + parameters.filter { it.hasParameterAnnotation(RequestPart::class.java) }.flatMap { parameter ->
            val name = parameter.getParameterAnnotation(RequestPart::class.java)!!.let { it.name.ifEmpty { it.value } }
            nulJson(sharedMapper.constructType(parameter.genericParameterType)).map { json ->
                formProbe("$label | $name $json", httpMethod, path, listOf(FormPart(name, MediaType.APPLICATION_JSON_VALUE, json)))
            }
        } + parameters.filter { it.hasParameterAnnotation(RequestBody::class.java) }
            .flatMap { nulJson(sharedMapper.constructType(it.genericParameterType)) }
            .map { json -> Probe("$label | $json", httpMethod, path, json.toByteArray(), MediaType.APPLICATION_JSON_VALUE) }
    }

    private class FormPart(val name: String, val type: String, val value: String)

    private fun formProbe(key: String, method: String, path: String, parts: List<FormPart>): Probe {
        val body = parts.joinToString("", postfix = "--nul--\r\n") {
            "--nul\r\nContent-Disposition: form-data; name=\"${it.name}\"\r\nContent-Type: ${it.type}\r\n\r\n${it.value}\r\n"
        }
        return Probe(key, method, path, body.toByteArray(), "multipart/form-data; boundary=nul")
    }

    /** 파일이 아닌 쿼리나 폼 칸: `@RequestParam`과 `@ModelAttribute` 객체의 칸. 숫자나 UUID 칸도 글자로 들어온다. */
    private fun valueNames(parameters: List<MethodParameter>): List<String> = parameters.flatMap { parameter ->
        val requestParam = parameter.getParameterAnnotation(RequestParam::class.java)
        when {
            requestParam != null && !parameter.parameterType.isArray && parameter.parameterType != MultipartFile::class.java ->
                listOf(requestParam.name.ifEmpty { requestParam.value }.ifEmpty { parameter.parameterName!! })
            parameter.hasParameterAnnotation(ModelAttribute::class.java) ->
                parameter.parameterType.declaredFields.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }.map { it.name }
            else -> emptyList()
        }
    }

    /** 본문 형식 안의 글자 칸마다, 그 칸만 NUL로 채운 JSON. */
    private fun nulJson(type: JavaType): List<String> = when {
        type.rawClass == String::class.java -> listOf("\"a\\u0000\"")
        type.isCollectionLikeType -> nulJson(type.contentType).map { "[$it]" }
        type.rawClass.name.startsWith("com.pawbridge.") && !type.isEnumType ->
            sharedMapper.deserializationConfig.introspect(type).findProperties()
                .flatMap { property -> nulJson(property.primaryType).map { "{\"${property.name}\":$it}" } }
        // 이름만 정해진 칸(이용 기록의 detail): 값이 글자일 때와 목록 안의 글자일 때.
        type.isMapLikeType && type.contentType.rawClass == Any::class.java ->
            listOf("{\"a\":\"a\\u0000\"}", "{\"a\":[\"a\\u0000\"]}")
        // 칸을 미리 알 수 없는 본문이 생기면 조용히 건너뛰지 않고 여기서 멈춰, 시험에 경우를 더하게 한다.
        type.isMapLikeType || type.rawClass == Any::class.java || JsonNode::class.java.isAssignableFrom(type.rawClass) ->
            error("NUL 칸을 만들 수 없는 본문 형식: $type")
        else -> emptyList()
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
        const val NUL = '\u0000'
        const val NUL_IN_QUERY = "a%00"
        const val NUL_MESSAGE = "\"message\":\"요청에 사용할 수 없는 문자가 있습니다.\""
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
