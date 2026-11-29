package com.pawbridge.backend.animal.internal.chatbot.web

import com.pawbridge.backend.animal.internal.chatbot.infrastructure.dto.ChatbotMessageRequest
import com.pawbridge.backend.animal.internal.chatbot.infrastructure.dto.ChatbotMessageResponse
import com.pawbridge.backend.animal.internal.chatbot.infrastructure.service.ChatbotService
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * 메인 화면처럼 특정 동물 공고 없이 묻는 포우 AI. 공고 있는 질문([ChatbotController])과 같은 서비스, 가드,
 * 요청 횟수 제한, 기록 방식을 쓰고 동물만 비운다. 공개 경로이며 유효한 로그인 토큰만 회원 번호로 넘긴다.
 */
@RestController
@RequestMapping("/api/v1/chat/messages")
class GeneralChatbotController(
    private val chatbotService: ChatbotService,
) {

    @PostMapping
    fun createMessage(
        @Valid @RequestBody request: ChatbotMessageRequest,
        @AuthenticationPrincipal memberId: Long?,
        httpRequest: HttpServletRequest,
        httpResponse: HttpServletResponse,
    ): ResponseEntity<ChatbotMessageResponse> {
        return ResponseEntity.ok(chatbotService.createMessage(null, request, memberId, httpRequest, httpResponse))
    }
}
