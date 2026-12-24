package com.pawbridge.backend.boot.web

import com.pawbridge.backend.boot.configuration.NulInJsonException
import com.pawbridge.backend.common.error.BusinessException
import com.pawbridge.backend.common.error.BusinessExceptionTranslator
import com.pawbridge.backend.common.error.ErrorResponse
import java.util.Collections
import java.util.IdentityHashMap
import org.apache.coyote.BadRequestException
import org.apache.tomcat.util.http.fileupload.FileUploadException
import org.apache.tomcat.util.http.fileupload.InvalidFileNameException
import org.apache.tomcat.util.http.fileupload.MultipartStream
import org.apache.tomcat.util.http.fileupload.impl.IOFileUploadException
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.TypeMismatchException
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.core.AuthenticationException
import org.springframework.security.web.firewall.RequestRejectedException
import org.springframework.validation.BindException
import org.springframework.web.HttpMediaTypeNotAcceptableException
import org.springframework.web.HttpMediaTypeNotSupportedException
import org.springframework.web.HttpRequestMethodNotSupportedException
import org.springframework.web.bind.MissingPathVariableException
import org.springframework.web.bind.MissingRequestHeaderException
import org.springframework.web.bind.MissingServletRequestParameterException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.context.request.WebRequest
import org.springframework.web.method.annotation.HandlerMethodValidationException
import org.springframework.web.multipart.MaxUploadSizeExceededException
import org.springframework.web.multipart.MultipartException
import org.springframework.web.multipart.support.MissingServletRequestPartException
import org.springframework.web.server.ResponseStatusException
import org.springframework.web.servlet.NoHandlerFoundException
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler
import org.springframework.web.servlet.resource.NoResourceFoundException

/**
 * 모듈 어드바이스가 처리하지 않은 오류를 한 모양([ErrorResponse])으로 돌려주는 마지막 어드바이스.
 *
 * Spring은 어드바이스를 순서대로 보며, 그 예외를 처리할 메서드가 있는 첫 어드바이스를 쓴다. 이 어드바이스는
 * 모든 예외를 받으므로 맨 뒤에 있어야 모듈 어드바이스를 가로채지 않는다. 순서를 지정하지 않은 모듈 어드바이스도
 * 같은 맨 뒤 값을 받아 등록 순서로 갈리므로, 이 클래스는 `PawBridgeApplication`의 `@Import` 목록 마지막에 둔다.
 * 운영 앱에서 맨 뒤인지는 계약 시험(`ErrorResponseContractTest`)이 확인한다.
 *
 * - 업무 예외([BusinessException]): 예외가 정한 상태, 오류 코드, 문구로 응답한다.
 * - Spring 표준 예외(타입 불일치, 필수 값 누락, 본문 깨짐, 404, 405, 415 등): [ResponseEntityExceptionHandler]가
 *   정한 상태와 헤더(405의 `Allow` 등)를 그대로 쓰고, 문구만 한국어로 바꾼다. 오류 코드는 상태 이름이다.
 * - 보안 예외: 처리하지 않고 다시 던진다. Spring Security가 설정대로 401이나 403으로 응답한다.
 * - 그 밖의 예외: 모듈이 등록한 변환 규칙([BusinessExceptionTranslator])이 업무 오류로 바꾸면 그대로 응답하고,
 *   아니면 500. 예외 문구에는 개인 정보나 SQL 값이 섞일 수 있어 응답과 로그 모두에 싣지 않는다.
 */
@Order(Ordered.LOWEST_PRECEDENCE)
@RestControllerAdvice
class CommonExceptionHandler(
    private val translators: ObjectProvider<BusinessExceptionTranslator>,
) : ResponseEntityExceptionHandler() {
    @ExceptionHandler(BusinessException::class)
    fun business(failure: BusinessException): ResponseEntity<ErrorResponse> {
        return ResponseEntity.status(failure.status)
            .body(ErrorResponse(failure.status, failure.errorCode, failure.message))
    }

    // 같은 예외를 다시 던지면 Spring은 이 어드바이스가 처리하지 않은 것으로 보고 보안 필터까지 올려 보낸다.
    @ExceptionHandler(AccessDeniedException::class, AuthenticationException::class)
    fun security(failure: RuntimeException): Nothing = throw failure

    // MethodArgumentNotValidException(BindException의 하위)은 ResponseEntityExceptionHandler가 먼저 받는다.
    @ExceptionHandler(BindException::class)
    fun binding(failure: BindException, request: WebRequest): ResponseEntity<Any>? {
        return handleExceptionInternal(failure, null, HttpHeaders(), HttpStatus.BAD_REQUEST, request)
    }

    // 쿼리와 폼 값은 컨트롤러 인자를 만들며 처음 읽을 때 검사되어, 방화벽의 거절이 필터가 아니라 여기로 온다.
    @ExceptionHandler(RequestRejectedException::class)
    fun rejected(failure: RequestRejectedException, request: WebRequest): ResponseEntity<Any>? {
        return handleExceptionInternal(failure, null, HttpHeaders(), HttpStatus.BAD_REQUEST, request)
    }

    // 크기 초과(MaxUploadSizeExceededException)는 ResponseEntityExceptionHandler가 먼저 받아 413으로 답한다.
    @ExceptionHandler(MultipartException::class)
    fun upload(failure: MultipartException, request: WebRequest): ResponseEntity<Any>? {
        // 원인이 없는 것은 업로드 API에 업로드 형식이 아닌 요청이 온 경우다.
        if (failure.cause != null && causes(failure).none(::isBrokenUpload)) {
            return unexpected(failure, request)
        }
        return handleExceptionInternal(failure, null, HttpHeaders(), HttpStatus.BAD_REQUEST, request)
    }

    @ExceptionHandler(Exception::class)
    fun unexpected(failure: Exception, request: WebRequest): ResponseEntity<Any>? {
        val translated = translate(failure)
        if (translated != null) {
            return ResponseEntity.status(translated.status)
                .body(ErrorResponse(translated.status, translated.errorCode, translated.message))
        }
        LOG.error("처리하지 못한 오류(예외 문구 제외):\n{}", diagnosticTrace(failure))
        return handleExceptionInternal(failure, null, HttpHeaders(), HttpStatus.INTERNAL_SERVER_ERROR, request)
    }

    // ResponseEntityExceptionHandler의 모든 처리가 이 메서드를 지나므로, 여기서 본문만 공통 모양으로 바꾼다.
    override fun handleExceptionInternal(
        ex: Exception,
        body: Any?,
        headers: HttpHeaders,
        statusCode: HttpStatusCode,
        request: WebRequest,
    ): ResponseEntity<Any>? {
        val status = statusCode.value()
        val errorCode = HttpStatus.resolve(status)?.name ?: "HTTP_$status"
        val response = ErrorResponse(status, errorCode, messageOf(ex, status))
        return super.handleExceptionInternal(ex, response, headers, statusCode, request)
    }

    private fun messageOf(failure: Exception, status: Int): String {
        if (status >= 500) {
            return INTERNAL_ERROR_MESSAGE
        }
        return when (failure) {
            is MissingServletRequestParameterException ->
                "필수 요청 파라미터 '${failure.parameterName}'(이)가 누락되었습니다."
            is MissingServletRequestPartException -> "필수 요청 파트 '${failure.requestPartName}'(이)가 누락되었습니다."
            is MissingRequestHeaderException -> "필수 요청 헤더 '${failure.headerName}'(이)가 누락되었습니다."
            // 공백 경로 값은 null로 변환된 뒤 이 예외가 되므로, 형식 오류와 같은 문구를 준다.
            is MissingPathVariableException -> "요청 값 '${failure.variableName}'의 형식이 올바르지 않습니다."
            is TypeMismatchException -> failure.propertyName
                ?.let { name -> "요청 값 '$name'의 형식이 올바르지 않습니다." }
                ?: "요청 값의 형식이 올바르지 않습니다."
            is RequestRejectedException -> UNUSABLE_CHARACTER_MESSAGE
            is HttpMessageNotReadableException ->
                if (failure.cause is NulInJsonException) UNUSABLE_CHARACTER_MESSAGE else "요청 본문 형식이 올바르지 않습니다."
            is BindException -> bindingMessage(failure)
            is HandlerMethodValidationException -> "요청 값이 올바르지 않습니다."
            is HttpMediaTypeNotSupportedException -> "지원하지 않는 요청 형식입니다."
            is HttpMediaTypeNotAcceptableException -> "지원하지 않는 응답 형식입니다."
            is HttpRequestMethodNotSupportedException -> "지원하지 않는 요청 방식입니다."
            is NoResourceFoundException, is NoHandlerFoundException -> "요청한 주소를 찾을 수 없습니다."
            is MaxUploadSizeExceededException -> "업로드할 수 있는 크기를 넘었습니다."
            is MultipartException ->
                if (causes(failure).any { it is InvalidFileNameException }) UNUSABLE_CHARACTER_MESSAGE else "업로드 요청 형식이 올바르지 않습니다."
            // 이 저장소는 ResponseStatusException의 사유를 사용자 문구로 쓴다(예: 실종 동물 사진 검색).
            is ResponseStatusException -> failure.reason?.takeIf { it.isNotBlank() } ?: "요청을 처리할 수 없습니다."
            else -> "요청을 처리할 수 없습니다."
        }
    }

    /**
     * 보낸 쪽 문제인 경우만 고른다: 형식, 파일 이름, 파일 수, 이름의 퍼센트 표기. `IOFileUploadException`은 디스크
     * 부족처럼 서버 쪽 원인도 담으므로 빼서 500과 오류 로그로 남긴다. 끝 표시가 없는 본문(`MalformedStreamException`)과
     * 보내다 끊긴 연결(`ClientAbortException`, `BadRequestException`의 하위)도 이것으로 오므로 그 안의 원인으로 알아본다.
     */
    private fun isBrokenUpload(cause: Throwable): Boolean =
        (cause is FileUploadException && cause !is IOFileUploadException) ||
            cause is MultipartStream.MalformedStreamException || cause is BadRequestException ||
            cause is InvalidFileNameException || cause is IllegalArgumentException

    private fun causes(failure: Throwable): Sequence<Throwable> =
        generateSequence(failure.cause) { it.cause }.take(MAX_LOGGED_CAUSES)

    private fun translate(failure: Exception): BusinessException? {
        for (translator in translators.orderedStream()) {
            val translated = translator.translate(failure)
            if (translated != null) {
                return translated
            }
        }
        return null
    }

    // 형 변환 실패는 Spring 영어 문구와 내부 타입 이름이 들어 있어 어느 값인지만 알린다.
    // 제약 위반 문구는 요청 객체에 적은 사용자 문구라 "필드: 문구"로 그대로 보낸다.
    private fun bindingMessage(failure: BindException): String {
        val errors = failure.bindingResult.fieldErrors
        val conversions = errors.filter { error -> error.isBindingFailure }
        if (conversions.isNotEmpty() || errors.isEmpty()) {
            return invalidFields(conversions.map { error -> error.field })
        }
        return errors
            .map { error -> error.defaultMessage?.let { text -> "${error.field}: $text" } ?: error.field }
            .distinct()
            .sorted()
            .joinToString(", ")
    }

    private fun invalidFields(fields: List<String>): String {
        val names = fields.distinct().sorted()
        if (names.isEmpty()) {
            return "요청 값이 올바르지 않습니다."
        }
        return "요청 값이 올바르지 않습니다: " + names.joinToString(", ")
    }

    // 예외 종류와 호출 위치만 남긴다. 예외 문구는 개인 정보나 SQL 값을 담을 수 있어 뺀다.
    private fun diagnosticTrace(failure: Throwable): String {
        val trace = StringBuilder()
        val visited: MutableSet<Throwable> = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        var current: Throwable? = failure
        var depth = 0
        while (current != null && depth < MAX_LOGGED_CAUSES && visited.add(current)) {
            trace.append(current.javaClass.name).append('\n')
            val frames = current.stackTrace
            for (index in 0 until minOf(frames.size, MAX_LOGGED_FRAMES)) {
                val frame = frames[index]
                trace.append("  at ").append(frame.className).append('.').append(frame.methodName)
                    .append(':').append(frame.lineNumber).append('\n')
            }
            current = current.cause
            depth++
        }
        return trace.substring(0, minOf(trace.length, MAX_DIAGNOSTIC_LENGTH))
    }

    private companion object {
        private val LOG = LoggerFactory.getLogger(CommonExceptionHandler::class.java)
        private const val INTERNAL_ERROR_MESSAGE = "서버 내부 오류가 발생했습니다."
        private const val UNUSABLE_CHARACTER_MESSAGE = "요청에 사용할 수 없는 문자가 있습니다."
        private const val MAX_LOGGED_CAUSES = 4
        private const val MAX_LOGGED_FRAMES = 6
        private const val MAX_DIAGNOSTIC_LENGTH = 4096
    }
}
