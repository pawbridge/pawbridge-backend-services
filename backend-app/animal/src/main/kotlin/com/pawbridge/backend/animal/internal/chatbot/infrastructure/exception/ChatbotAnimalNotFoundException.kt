package com.pawbridge.backend.animal.internal.chatbot.infrastructure.exception

import com.pawbridge.backend.common.error.BusinessException

class ChatbotAnimalNotFoundException : BusinessException(404, "ANIMAL_NOT_FOUND", "동물을 찾을 수 없습니다")
