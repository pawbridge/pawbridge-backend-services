package com.pawbridge.backend.boot.configuration

import com.pawbridge.backend.community.internal.application.ActiveMemberLock
import com.pawbridge.backend.community.internal.application.WriteRateLimit
import com.pawbridge.backend.community.internal.comment.application.CommentDeletion
import com.pawbridge.backend.community.internal.comment.application.CommentModification
import com.pawbridge.backend.community.internal.comment.application.CommentReader
import com.pawbridge.backend.community.internal.comment.application.CommentWriter
import com.pawbridge.backend.community.internal.comment.application.CreateComment
import com.pawbridge.backend.community.internal.comment.application.UpdateComment
import com.pawbridge.backend.community.internal.comment.infrastructure.JdbcCommentDeletion
import com.pawbridge.backend.community.internal.comment.infrastructure.JdbcCommentWriter
import com.pawbridge.backend.community.internal.comment.web.CommentCreateController
import com.pawbridge.backend.community.internal.comment.web.CommentDeleteController
import com.pawbridge.backend.community.internal.comment.web.CommentUpdateController
import com.pawbridge.backend.community.internal.post.application.PostReader
import com.pawbridge.backend.user.api.ContactMemberQuery
import com.pawbridge.backend.user.api.UserNicknameQuery
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock

@Configuration(proxyBeanMethods = false)
@Import(ServiceClockConfiguration::class)
class CommentWriteConfiguration {
    @Bean
    fun commentWriter(
        @Qualifier("writeJdbc") jdbc: JdbcTemplate,
        @Qualifier("writeTransaction") transaction: TransactionTemplate,
        @Qualifier("serviceClock") clock: Clock,
        activeMembers: ActiveMemberLock,
    ): JdbcCommentWriter {
        return JdbcCommentWriter(jdbc, transaction, clock, activeMembers)
    }

    @Bean
    fun createComment(
        posts: PostReader,
        members: ContactMemberQuery,
        comments: CommentWriter,
        writeRateLimit: WriteRateLimit,
    ): CreateComment {
        return CreateComment(posts, members, comments, writeRateLimit)
    }

    @Bean
    fun commentCreateController(createComment: CreateComment): CommentCreateController {
        return CommentCreateController(createComment)
    }

    @Bean
    fun commentDeletion(
        @Qualifier("writeJdbc") jdbc: JdbcTemplate,
        @Qualifier("writeTransaction") transaction: TransactionTemplate,
    ): CommentDeletion {
        return JdbcCommentDeletion(jdbc, transaction)
    }

    @Bean
    fun commentDeleteController(deletion: CommentDeletion): CommentDeleteController {
        return CommentDeleteController(deletion)
    }

    @Bean
    fun updateComment(
        comments: CommentReader,
        users: UserNicknameQuery,
        modification: CommentModification,
    ): UpdateComment {
        return UpdateComment(comments, users, modification)
    }

    @Bean
    fun commentUpdateController(updateComment: UpdateComment): CommentUpdateController {
        return CommentUpdateController(updateComment)
    }
}
