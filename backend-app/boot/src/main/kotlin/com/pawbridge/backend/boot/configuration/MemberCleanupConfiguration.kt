package com.pawbridge.backend.boot.configuration

import com.fasterxml.jackson.databind.ObjectMapper
import com.pawbridge.backend.animal.internal.chatbot.infrastructure.repository.JdbcChatbotMemberCleanup
import com.pawbridge.backend.community.api.ContactMemberCleanup
import com.pawbridge.backend.community.internal.chat.application.MemberChatHints
import com.pawbridge.backend.community.internal.chat.application.MemberChatModels.Signal
import com.pawbridge.backend.community.internal.note.application.CleanupContactMember
import com.pawbridge.backend.community.internal.note.application.ContactMemberCleanupStore
import com.pawbridge.backend.community.internal.note.infrastructure.JdbcContactMemberCleanupStore
import com.pawbridge.backend.community.internal.note.web.PrivateNoteStreamRegistry
import com.pawbridge.backend.community.internal.post.application.PostMediaRemover
import com.pawbridge.backend.community.internal.usage.infrastructure.JdbcUsageMemberCleanup
import com.pawbridge.backend.user.api.ContactMemberQuery
import com.pawbridge.backend.user.internal.deletion.application.UserDeletion
import com.pawbridge.backend.user.internal.deletion.infrastructure.JdbcUserDeletion
import com.pawbridge.backend.user.internal.deletion.web.AdminUserDeletionController
import com.pawbridge.backend.user.internal.session.application.UserSessionRevoker
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.support.JdbcTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/** Synchronous SQL cleanup remains single-owned; chat and note hints follow its commit. */
@Configuration(proxyBeanMethods = false)
class MemberCleanupConfiguration(
    @Value("\${pawbridge.chat.enabled:\${MEMBER_CHAT_ENABLED:false}}") private val chatEnabled: Boolean,
) {
    @Bean
    fun contactMemberCleanupStore(
        @Qualifier("writeJdbc") jdbc: JdbcTemplate,
        @Qualifier("writeTransactionManager") manager: JdbcTransactionManager,
        mapper: ObjectMapper,
        media: PostMediaRemover,
        streams: PrivateNoteStreamRegistry,
        chatHints: ObjectProvider<MemberChatHints>,
    ): ContactMemberCleanupStore {
        val chat: MemberChatHints? = if (chatEnabled) chatHints.getIfAvailable() else null
        if (chatEnabled && chat == null) {
            throw IllegalStateException("Member cleanup with chat enabled requires verified Redis withdrawal wiring")
        }
        val transaction = TransactionTemplate(manager)
        transaction.timeout = 15
        return JdbcContactMemberCleanupStore(jdbc, transaction, mapper, media) { memberId ->
            if (chat != null) {
                try {
                    chat.publish(Signal(memberId, "WITHDRAWN", null, 0))
                } catch (failure: RuntimeException) {
                    LoggerFactory.getLogger(MemberCleanupConfiguration::class.java)
                        .warn("Chat withdrawal hint unavailable ({})", failure.javaClass.simpleName)
                }
            }
            streams.closeMember(memberId)
            streams.resyncAll()
        }
    }

    @Bean
    fun contactMemberCleanup(members: ContactMemberQuery, store: ContactMemberCleanupStore): ContactMemberCleanup {
        return CleanupContactMember(members, store)
    }

    /**
     * 삭제를 시작하면 대기 표식과 함께 로그인 세션을 폐기한다. 이어지는 정리는 다시 시도할 수 있으며, 쪽지와 채팅을 정리하고
     * 회원이 쓴 글, 댓글, 실종 제보를 지우고 AI 입양 도우미 대화와 이용 기록에서 회원 번호를 지운다.
     * 대화와 기록은 보관 기간까지 남는다.
     */
    @Bean
    fun userDeletion(
        @Qualifier("writeJdbc") jdbc: JdbcTemplate,
        @Qualifier("writeTransactionManager") manager: JdbcTransactionManager,
        cleanup: ContactMemberCleanup,
        sessions: ObjectProvider<UserSessionRevoker>,
    ): UserDeletion {
        val transaction = TransactionTemplate(manager)
        transaction.timeout = 15
        val revoker: UserSessionRevoker = sessions.getIfAvailable { UserSessionRevoker.NONE }
        val chatbotMembers = JdbcChatbotMemberCleanup(jdbc)
        val usageMembers = JdbcUsageMemberCleanup(jdbc)
        return JdbcUserDeletion(
            jdbc,
            transaction,
            { memberId ->
                cleanup.remove(memberId)
                chatbotMembers.forget(memberId)
                usageMembers.forget(memberId)
            },
            revoker,
        )
    }

    @Bean
    fun adminUserDeletionController(deletion: UserDeletion): AdminUserDeletionController {
        return AdminUserDeletionController(deletion)
    }
}
