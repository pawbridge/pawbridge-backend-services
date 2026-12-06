package com.pawbridge.backend.animal.internal.chatbot.infrastructure.exception

import com.pawbridge.backend.common.error.BusinessException

open class ChatbotRateLimitExceededException : BusinessException(429, "CHATBOT_RATE_LIMITED", "챗봇 사용량이 많습니다. 잠시 후 다시 시도해주세요.")
