package com.pawbridge.backend.animal.internal.chatbot.infrastructure.repository

import com.pawbridge.backend.animal.internal.chatbot.infrastructure.entity.ChatbotSession
import org.springframework.data.jpa.repository.JpaRepository
import java.util.Optional

interface ChatbotSessionRepository : JpaRepository<ChatbotSession, String> {

    fun findByIdAndAnonymousSessionIdAndAnimal_Id(
        id: String?,
        anonymousSessionId: String?,
        animalId: Long?,
    ): Optional<ChatbotSession>

    /** 공고 없이 시작한 대화(메인 화면). 공고가 있는 대화의 id로는 이어 묻지 못한다. */
    fun findByIdAndAnonymousSessionIdAndAnimalIsNull(
        id: String?,
        anonymousSessionId: String?,
    ): Optional<ChatbotSession>
}
