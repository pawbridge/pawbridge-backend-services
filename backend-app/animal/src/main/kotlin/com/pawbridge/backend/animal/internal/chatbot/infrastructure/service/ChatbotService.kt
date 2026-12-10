package com.pawbridge.backend.animal.internal.chatbot.infrastructure.service

import com.pawbridge.backend.animal.internal.application.AnimalInvalidRequestException
import com.pawbridge.backend.animal.internal.chatbot.infrastructure.client.PythonChatbotClient
import com.pawbridge.backend.animal.internal.chatbot.infrastructure.client.dto.PythonChatbotMessageRequest
import com.pawbridge.backend.animal.internal.chatbot.infrastructure.client.dto.PythonChatbotMessageResponse
import com.pawbridge.backend.animal.internal.chatbot.infrastructure.dto.AnimalChatbotContext
import com.pawbridge.backend.animal.internal.chatbot.infrastructure.dto.ChatbotGuardResult
import com.pawbridge.backend.animal.internal.chatbot.infrastructure.dto.ChatbotMessageRequest
import com.pawbridge.backend.animal.internal.chatbot.infrastructure.dto.ChatbotMessageResponse
import com.pawbridge.backend.animal.internal.chatbot.infrastructure.dto.ChatbotRecentMessage
import com.pawbridge.backend.animal.internal.chatbot.infrastructure.dto.ShelterChatbotContext
import com.pawbridge.backend.animal.internal.chatbot.infrastructure.dto.ShelterFacility
import com.pawbridge.backend.animal.internal.chatbot.infrastructure.dto.ShelterPublicHours
import com.pawbridge.backend.animal.internal.chatbot.infrastructure.entity.ChatbotBlockLog
import com.pawbridge.backend.animal.internal.chatbot.infrastructure.entity.ChatbotDeviceType
import com.pawbridge.backend.animal.internal.chatbot.infrastructure.entity.ChatbotMessage
import com.pawbridge.backend.animal.internal.chatbot.infrastructure.entity.ChatbotSession
import com.pawbridge.backend.animal.internal.chatbot.infrastructure.exception.ChatbotAnimalNotFoundException
import com.pawbridge.backend.animal.internal.chatbot.infrastructure.repository.ChatbotBlockLogRepository
import com.pawbridge.backend.animal.internal.chatbot.infrastructure.repository.ChatbotMessageRepository
import com.pawbridge.backend.animal.internal.chatbot.infrastructure.repository.ChatbotSessionRepository
import com.pawbridge.backend.animal.internal.command.infrastructure.entity.Animal
import com.pawbridge.backend.animal.internal.command.infrastructure.entity.Shelter
import com.pawbridge.backend.animal.internal.command.infrastructure.repository.AnimalRepository
import com.pawbridge.backend.animal.internal.command.infrastructure.repository.ShelterPublicInformationRepository
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.transaction.support.TransactionOperations

class ChatbotService(
    private val animalRepository: AnimalRepository,
    private val chatbotSessionRepository: ChatbotSessionRepository,
    private val chatbotMessageRepository: ChatbotMessageRepository,
    private val chatbotBlockLogRepository: ChatbotBlockLogRepository,
    private val chatbotCookieService: ChatbotCookieService,
    private val chatbotClientIpResolver: ChatbotClientIpResolver,
    private val chatbotIpHashService: ChatbotIpHashService,
    private val chatbotRateLimitService: ChatbotRateLimitService,
    private val chatbotGuardService: ChatbotGuardService,
    private val pythonAiServiceClient: PythonChatbotClient,
    private val pythonAiInternalApiKey: String?,
    private val shelterPublicInformation: ShelterPublicInformationRepository,
    private val reads: TransactionOperations,
    private val writes: TransactionOperations,
) {

    /**
     * [animalId]가 null이면 메인 화면처럼 특정 공고 없이 묻는 대화다. 공고와 보호소 정보 없이 Python에 보내고
     * 세션과 차단 기록의 동물도 비운다. 공고 없는 대화와 공고 있는 대화는 서로 이어 묻지 못한다.
     *
     * [memberId]는 로그인한 요청의 회원 번호이고 비로그인이면 null이다. 새 대화를 시작할 때만 세션에 남기며,
     * 이어지는 질문에서는 기존 세션의 값을 바꾸지 않는다.
     */
    fun createMessage(
        animalId: Long?,
        request: ChatbotMessageRequest,
        memberId: Long?,
        httpRequest: HttpServletRequest,
        httpResponse: HttpServletResponse,
    ): ChatbotMessageResponse {
        val anonymousSessionId = chatbotCookieService.resolveAnonymousSessionId(httpRequest, httpResponse)
        val clientIp = chatbotClientIpResolver.resolve(httpRequest)
        val ipHash = chatbotIpHashService.hash(clientIp)

        val animal = animalId?.let { id ->
            reads.execute {
                animalRepository.findWithShelterById(id)
                    .orElseThrow { ChatbotAnimalNotFoundException() }
            }!!
        }
        val session = resolveSession(request.sessionId, anonymousSessionId, animal) {
            ChatbotSession(
                anonymousSessionId,
                animal,
                memberId,
                ChatbotDeviceType.fromUserAgent(httpRequest.getHeader(HttpHeaders.USER_AGENT)),
            )
        }
        chatbotRateLimitService.check(anonymousSessionId, ipHash)

        if (reads.execute { chatbotMessageRepository.countBySession(session) }!! >= MAX_SESSION_MESSAGES) {
            val guardResult = ChatbotGuardResult.blocked(
                "RATE_LIMIT",
                "SESSION_MESSAGE_LIMIT",
                "이 대화에서 사용할 수 있는 메시지 수를 초과했습니다. 새로고침 후 새 대화를 시작해주세요.",
                false,
            )
            saveBlockLog(animal, anonymousSessionId, ipHash, request.question, guardResult)
            return blockedResponse(session, guardResult)
        }

        val guardResult = chatbotGuardService.inspect(request.question)
        if (guardResult.blocked) {
            saveBlockLog(animal, anonymousSessionId, ipHash, request.question, guardResult)
            return blockedResponse(session, guardResult)
        }

        val recentMessages = getRecentMessages(session)

        val aiResponse = pythonAiServiceClient.createChatbotMessage(
            pythonAiInternalApiKey,
            PythonChatbotMessageRequest(
                animal?.id,
                animal?.let(::toAnimalContext),
                animal?.let(::toShelterContext),
                recentMessages,
                guardResult.questionForLlm,
            ),
        )

        // Java와 같이 응답 필드는 쓰기 트랜잭션 안에서 읽는다(응답이 null이면 트랜잭션 안에서 NPE).
        writes.executeWithoutResult {
            chatbotMessageRepository.saveAll(
                java.util.List.of(
                    ChatbotMessage.user(session, guardResult.questionForLlm),
                    ChatbotMessage.assistant(
                        session,
                        answerToSave(aiResponse!!),
                        aiResponse.provider,
                        aiResponse.safetyNotice,
                    ),
                ),
            )
        }

        return ChatbotMessageResponse(
            session.id,
            aiResponse!!.answer,
            aiResponse.safetyNotice,
            aiResponse.provider,
            aiResponse.sources.orEmpty(),
            aiResponse.healthCards.orEmpty(),
        )
    }

    private fun blockedResponse(session: ChatbotSession, guardResult: ChatbotGuardResult): ChatbotMessageResponse {
        return ChatbotMessageResponse(
            session.id,
            guardResult.userMessage,
            SAFETY_NOTICE,
            "guard",
        )
    }

    private fun saveBlockLog(
        animal: Animal?,
        anonymousSessionId: String,
        ipHash: String,
        question: String?,
        guardResult: ChatbotGuardResult,
    ) {
        val preview = if (guardResult.sensitive) null else toPreview(question)
        writes.executeWithoutResult {
            chatbotBlockLogRepository.save(
                ChatbotBlockLog(
                    animal,
                    anonymousSessionId,
                    ipHash,
                    guardResult.category,
                    guardResult.reason,
                    question?.length ?: 0,
                    preview,
                ),
            )
        }
    }

    private fun toPreview(question: String?): String? {
        if (question == null || isBlank(question)) {
            return null
        }
        val normalized = javaTrim(question)
        if (normalized.length <= QUESTION_PREVIEW_MAX_LENGTH) {
            return normalized
        }
        return normalized.substring(0, QUESTION_PREVIEW_MAX_LENGTH)
    }

    private fun resolveSession(
        sessionId: String?,
        anonymousSessionId: String,
        animal: Animal?,
        newSession: () -> ChatbotSession,
    ): ChatbotSession {
        if (sessionId != null && !isBlank(sessionId)) {
            return reads.execute {
                val found = if (animal == null) {
                    chatbotSessionRepository.findByIdAndAnonymousSessionIdAndAnimalIsNull(sessionId, anonymousSessionId)
                } else {
                    chatbotSessionRepository.findByIdAndAnonymousSessionIdAndAnimal_Id(sessionId, anonymousSessionId, animal.id)
                }
                found.orElseThrow { AnimalInvalidRequestException("대화 기록을 찾을 수 없습니다. 새 대화로 다시 질문해 주세요.") }
            }!!
        }
        return writes.execute { chatbotSessionRepository.save(newSession()) }!!
    }

    private fun getRecentMessages(session: ChatbotSession): List<ChatbotRecentMessage> {
        val messages = ArrayList(
            reads.execute { chatbotMessageRepository.findTop6BySessionOrderByCreatedAtDesc(session) }!!,
        )
        messages.reverse()
        return messages.map { message ->
            ChatbotRecentMessage(
                message.role!!.apiValue,
                message.content,
            )
        }
    }

    private fun toAnimalContext(animal: Animal): AnimalChatbotContext {
        return AnimalChatbotContext(
            animal.species?.name,
            animal.breed,
            if (animal.birthYear != null) animal.birthYear.toString() + "년생" else null,
            animal.weight,
            animal.color,
            animal.gender?.name,
            animal.neuterStatus?.name,
            animal.specialMark,
            animal.apmsProcessState,
        )
    }

    // 동물은 findWithShelterById로 보호소와 함께 읽었으므로 트랜잭션 밖에서 읽어도 추가 조회가 없다.
    // 보호소가 없어도 공고 종료일은 보낸다. 빈 칸은 Python이 프롬프트에서 뺀다.
    private fun toShelterContext(animal: Animal): ShelterChatbotContext {
        val shelter = animal.shelter
        return ShelterChatbotContext(
            shelter?.name,
            shelter?.phone,
            shelter?.address,
            animal.noticeEndDate?.toString(),
            shelter?.adoptionProcedure,
            operatingHours(shelter),
        )
    }

    // 보호소가 PawBridge에 직접 적은 운영시간이 있으면 그것을 쓴다(보호소가 직접 고친 값이 더 최신일 가능성이 높다).
    // 비어 있을 때만 수집기가 공공데이터에서 모은 운영시간과 휴무일을 한 줄 글로 만들어 넣는다.
    // 한 시설이 여러 번 등록돼 등록 건마다 값이 다르므로 같은 시설의 등록 건을 모두 모아 만든다.
    // 이 경우 질문마다 조회가 두 번 늘어난다(등록 건 목록, 그 시설의 공공정보).
    private fun operatingHours(shelter: Shelter?): String? {
        if (shelter == null) {
            return null
        }
        val entered = shelter.operatingHours
        if (entered != null && !isBlank(entered)) {
            return entered
        }
        val shelterId = shelter.id ?: return entered
        val collected = reads.execute {
            val facility = ShelterFacility.sameFacility(shelterId, shelterPublicInformation.findShelterRegistrations())
            shelterPublicInformation.findByShelterIdIn(facility)
                .mapNotNull { information -> ShelterPublicHours.fromDetails(information.details) }
        }
        return ShelterPublicHours.describe(collected.orEmpty()) ?: entered
    }

    // 건강 해설 근거 번호([1])는 그 응답에서만 뜻이 있다. 저장된 답은 다음 질문의 최근 대화로 다시 쓰이고
    // 그때는 근거 번호가 새로 매겨지므로, 저장할 때만 지운다(화면으로 가는 답에는 남긴다).
    // 가드가 넣은 [PHONE], [EMAIL] 같은 표시는 숫자가 아니라 지우지 않는다.
    // Java String.isBlank(): empty or only Character.isWhitespace characters (Kotlin isBlank also accepts NBSP).
    private fun isBlank(value: String): Boolean = value.all { Character.isWhitespace(it) }

    // Java String.trim() removes every character up to U+0020; Kotlin trim() uses Character.isWhitespace.
    private fun javaTrim(value: String): String = value.trim { it <= ' ' }

    private companion object {
        private const val MAX_SESSION_MESSAGES = 20
        private const val QUESTION_PREVIEW_MAX_LENGTH = 200
        private const val SAFETY_NOTICE =
            "이 답변은 일반적인 참고 정보이며, 정확한 건강 상태나 치료 판단은 동물병원 또는 수의사에게 확인해 주세요."
    }
}

// 근거 번호는 한두 자리이고 [1, 3]처럼 묶이기도 하며, 앞의 공백 하나만 함께 지운다(줄바꿈은 남긴다).
private val CITATION = Regex("""[ \t]?\[\d{1,2}(,\s*\d{1,2})*]""")

/**
 * 대화 기록에 저장할 답. 건강 해설 근거 번호([1])는 그 응답에서만 뜻이 있고, 저장된 답은 다음 질문의
 * 최근 대화로 다시 쓰여 번호가 엇갈리므로 지운다. 출처가 붙은 답(건강 해설 RAG)만 지우고, 일반 답의
 * "[1] 건강" 같은 목록과 가드의 [PHONE] 표시는 그대로 둔다. 지워서 빈 글이 되면 원문을 둔다
 * (다음 질문의 최근 대화 검증이 빈 내용을 거부하므로).
 */
internal fun answerToSave(response: PythonChatbotMessageResponse): String? {
    val answer = response.answer
    if (answer == null || response.sources.isNullOrEmpty()) {
        return answer
    }
    val stripped = answer.replace(CITATION, "")
    return if (stripped.all { Character.isWhitespace(it) }) answer else stripped
}
