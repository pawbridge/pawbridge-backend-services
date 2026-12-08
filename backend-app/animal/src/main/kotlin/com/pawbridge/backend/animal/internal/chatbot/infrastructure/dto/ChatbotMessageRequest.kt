package com.pawbridge.backend.animal.internal.chatbot.infrastructure.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

// Java record는 컴포넌트 annotation을 생성자 인자·필드·접근자 세 곳에 붙이므로 같은 위치에 붙인다.
@JvmRecord
data class ChatbotMessageRequest(
    @param:Size(max = 36, message = "대화 번호 형식이 올바르지 않습니다.")
    @field:Size(max = 36, message = "대화 번호 형식이 올바르지 않습니다.")
    @get:Size(max = 36, message = "대화 번호 형식이 올바르지 않습니다.")
    val sessionId: String?,
    @param:NotBlank(message = "질문을 입력해 주세요.")
    @param:Size(max = 500, message = "질문은 500자 이하로 입력해 주세요.")
    @field:NotBlank(message = "질문을 입력해 주세요.")
    @field:Size(max = 500, message = "질문은 500자 이하로 입력해 주세요.")
    @get:NotBlank(message = "질문을 입력해 주세요.")
    @get:Size(max = 500, message = "질문은 500자 이하로 입력해 주세요.")
    val question: String?,
)
