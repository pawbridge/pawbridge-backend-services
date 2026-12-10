package com.pawbridge.backend.community.internal.chat.web

import com.pawbridge.backend.community.internal.chat.application.MemberChat
import com.pawbridge.backend.community.internal.chat.application.MemberChatModels.Failure
import com.pawbridge.backend.community.internal.chat.application.MemberChatModels.Send
import com.pawbridge.backend.community.internal.chat.application.MemberChatRejectedException
import com.pawbridge.backend.community.internal.chat.infrastructure.MemberChatTickets
import java.security.Principal
import java.time.Clock
import java.util.Optional
import org.springframework.http.HttpStatus
import org.springframework.messaging.handler.annotation.Header
import org.springframework.messaging.handler.annotation.MessageExceptionHandler
import org.springframework.messaging.handler.annotation.MessageMapping
import org.springframework.messaging.handler.annotation.Payload
import org.springframework.messaging.simp.SimpMessageHeaderAccessor
import org.springframework.messaging.simp.SimpMessageType
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.messaging.simp.annotation.SendToUser
import org.springframework.stereotype.Controller

@Controller
class MemberChatSocketController(
    private val service: MemberChat,
    private val messaging: SimpMessagingTemplate,
    private val clock: Clock,
) {

    // A Kotlin nullable parameter makes Spring treat the argument as optional and wrap it in java.util.Optional,
    // so the Principal is declared as Optional<Principal> (the Java original received the Principal itself).
    // `input` stays non-null: Spring requires the payload (`@Payload` is required by default), so an empty
    // payload fails in the argument resolver and reaches invalidFrame() exactly as before.
    @MessageMapping("/chat/send")
    fun send(
        @Payload input: Send,
        principal: Optional<Principal>,
        @Header("simpSessionId") sessionId: String,
    ) {
        val identity = principal.orElse(null)
        if (identity !is MemberChatTickets.Identity) {
            return
        }
        val response: Any = try {
            if (identity.expiresAt <= clock.millis()) {
                throw MemberChatRejectedException(HttpStatus.UNAUTHORIZED.value(), "LOGIN_REQUIRED", "로그인이 만료되었습니다.")
            }
            service.send(identity.memberId, input)
        } catch (rejected: MemberChatRejectedException) {
            Failure(input.requestId, rejected.status, rejected.message)
        } catch (unavailable: RuntimeException) {
            // 저장 전 실패와 커밋 중 실패를 함께 받는다. 커밋 중이면 저장 여부를 알 수 없으므로 단정하지 않는다.
            // 같은 requestId로 다시 보내면 한 번만 저장된다.
            Failure(input.requestId, 503, "메시지를 보내는 중 문제가 생겼습니다. 같은 메시지로 다시 시도하세요.")
        }
        // The application receipt belongs to the sending connection, not every tab of this member.
        val headers = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE)
        headers.sessionId = sessionId
        headers.setLeaveMutable(true)
        messaging.convertAndSendToUser(sessionId, "/queue/chat", response, headers.messageHeaders)
    }

    @MessageExceptionHandler(Exception::class)
    @SendToUser(value = ["/queue/chat"], broadcast = false)
    fun invalidFrame(): Failure {
        // Message conversion errors may contain the submitted body; suppress the exception entirely.
        return Failure(null, 400, "메시지 형식을 확인해 주세요.")
    }
}
