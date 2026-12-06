package com.pawbridge.backend.animal.internal.chatbot.web

import com.pawbridge.backend.common.error.ErrorResponse
import feign.FeignException
import org.slf4j.LoggerFactory
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice

/**
 * Python 챗봇 호출이 실패했을 때 그 응답 상태를 로그에 남긴다. 502는 Gemini 같은 상류 장애다.
 *
 * 그 밖의 오류는 boot 공통 어드바이스가 처리한다. 응답은 공통 어드바이스의 500과 같은 모양이다.
 * 오류 메시지에는 질문과 상류 응답이 섞일 수 있어 로그에도 종류 이름과 상태 코드만 남긴다.
 * 공통 어드바이스보다 먼저 보도록 순서를 한 칸 앞에 둔다.
 */
@Order(Ordered.LOWEST_PRECEDENCE - 1)
@RestControllerAdvice(assignableTypes = [ChatbotController::class, GeneralChatbotController::class])
class ChatbotExceptionHandler {
    @ExceptionHandler(FeignException::class)
    fun python(failure: FeignException): ResponseEntity<ErrorResponse> {
        val pythonStatus = if (failure.status() > 0) failure.status().toString() else "-"
        val cause = failure.cause?.javaClass?.simpleName ?: "-"
        LOG.error(
            "Chatbot request failed: error={} pythonStatus={} cause={}",
            failure.javaClass.simpleName,
            pythonStatus,
            cause,
        )
        return ResponseEntity.status(500).body(ErrorResponse(500, "INTERNAL_SERVER_ERROR", "서버 내부 오류가 발생했습니다."))
    }

    private companion object {
        private val LOG = LoggerFactory.getLogger(ChatbotExceptionHandler::class.java)
    }
}
