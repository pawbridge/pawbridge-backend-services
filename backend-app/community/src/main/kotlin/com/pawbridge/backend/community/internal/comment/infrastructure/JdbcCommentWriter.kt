package com.pawbridge.backend.community.internal.comment.infrastructure

import com.pawbridge.backend.community.internal.application.ActiveMemberLock
import com.pawbridge.backend.community.internal.comment.application.CommentModification
import com.pawbridge.backend.community.internal.comment.application.CommentNotFoundException
import com.pawbridge.backend.community.internal.comment.application.CommentSnapshot
import com.pawbridge.backend.community.internal.comment.application.CommentWriter
import com.pawbridge.backend.community.internal.comment.application.UnsupportedCommentCharactersException
import com.pawbridge.backend.community.internal.post.application.PostNotFoundException
import com.pawbridge.backend.community.internal.post.infrastructure.PostgresqlRollbackCharsetViolation
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.SQLException
import java.time.Clock
import java.time.LocalDateTime
import org.springframework.jdbc.core.JdbcOperations
import org.springframework.jdbc.core.PreparedStatementCreator
import org.springframework.jdbc.core.ResultSetExtractor
import org.springframework.transaction.support.TransactionCallback
import org.springframework.transaction.support.TransactionOperations

class JdbcCommentWriter(
    private val jdbc: JdbcOperations,
    private val transactions: TransactionOperations,
    private val clock: Clock,
    private val activeMembers: ActiveMemberLock,
) : CommentWriter, CommentModification {

    override fun create(postId: Long, authorId: Long, content: String?): CommentSnapshot {
        try {
            return transactions.execute { write(postId, authorId, content) }!!
        } catch (failure: RuntimeException) {
            // The shared detector covers this schema's named rollback charset constraints,
            // including errors raised while the transaction is committing.
            if (PostgresqlRollbackCharsetViolation.matches(failure)) {
                throw UnsupportedCommentCharactersException(failure)
            }
            throw failure
        }
    }

    override fun update(commentId: Long, content: String?) {
        try {
            transactions.execute(
                TransactionCallback<Any?> {
                    val updatedAt = LocalDateTime.now(clock)
                    // Ownership and dirty checking use the first snapshot.
                    val changed = jdbc.update(
                        PreparedStatementCreator { connection ->
                            prepareUpdate(connection, commentId, content, updatedAt)
                        },
                    )
                    // 확인한 뒤 다른 요청이 댓글을 지운 경우다.
                    if (changed != 1) {
                        throw CommentNotFoundException()
                    }
                    null
                },
            )
        } catch (failure: RuntimeException) {
            if (PostgresqlRollbackCharsetViolation.matches(failure)) {
                throw UnsupportedCommentCharactersException(failure)
            }
            throw failure
        }
    }

    private fun write(postId: Long, authorId: Long, content: String?): CommentSnapshot {
        activeMembers.require(authorId)
        val now = LocalDateTime.now(clock)
        val commentId: Long? = jdbc.query(
            PreparedStatementCreator { connection -> prepare(connection, postId, authorId, content, now) },
            ResultSetExtractor { result ->
                if (!result.next()) {
                    throw PostNotFoundException()
                }
                result.getLong("comment_id")
            },
        )
        if (commentId == null) {
            throw IllegalStateException("Comment insert returned no identity")
        }
        return CommentSnapshot(commentId, postId, authorId, content, now, now)
    }

    private fun prepareUpdate(
        connection: Connection,
        commentId: Long,
        content: String?,
        updatedAt: LocalDateTime,
    ): PreparedStatement {
        val statement = connection.prepareStatement(UPDATE_COMMENT)
        try {
            statement.setString(1, content)
            statement.setObject(2, updatedAt)
            statement.setLong(3, commentId)
            return statement
        } catch (failure: Exception) {
            try {
                statement.close()
            } catch (closeFailure: SQLException) {
                failure.addSuppressed(closeFailure)
            }
            throw failure
        }
    }

    private fun prepare(
        connection: Connection,
        postId: Long,
        authorId: Long,
        content: String?,
        now: LocalDateTime,
    ): PreparedStatement {
        val statement = connection.prepareStatement(INSERT_COMMENT)
        try {
            statement.setLong(1, authorId)
            statement.setString(2, content)
            statement.setObject(3, now)
            statement.setObject(4, now)
            statement.setLong(5, postId)
            return statement
        } catch (failure: Exception) {
            try {
                statement.close()
            } catch (closeFailure: SQLException) {
                failure.addSuppressed(closeFailure)
            }
            throw failure
        }
    }

    private companion object {
        // 글을 잠그고 있는 것을 확인하며 저장한다. 글을 지우는 중이면 기다렸다가 저장하지 않아, 글 없는 댓글이 남지 않는다.
        private val INSERT_COMMENT = """
            INSERT INTO pawbridge_community.comments
                (post_id, author_id, content, created_at, updated_at)
            SELECT post_id, ?, ?, ?, ?
            FROM pawbridge_community.posts
            WHERE post_id = ? AND deleted_at IS NULL
            FOR KEY SHARE
            RETURNING comment_id
        """.trimIndent() + "\n"

        private val UPDATE_COMMENT = """
            UPDATE pawbridge_community.comments
            SET content = ?, updated_at = ?
            WHERE comment_id = ?
        """.trimIndent() + "\n"
    }
}
