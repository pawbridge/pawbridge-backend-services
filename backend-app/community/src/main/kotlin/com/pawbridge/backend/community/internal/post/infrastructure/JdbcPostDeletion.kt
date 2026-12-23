package com.pawbridge.backend.community.internal.post.infrastructure

import com.pawbridge.backend.community.internal.post.application.PostDeletion
import com.pawbridge.backend.community.internal.post.application.PostNotFoundException
import com.pawbridge.backend.community.internal.post.domain.PostOwnership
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

class JdbcPostDeletion(
    private val jdbc: JdbcOperations,
    private val transactions: TransactionOperations,
    private val clock: Clock,
) : PostDeletion {

    override fun delete(postId: Long, authorId: Long) {
        transactions.execute(
            TransactionCallback<Any?> {
                deleteInTransaction(postId, authorId)
                null
            },
        )
    }

    private fun deleteInTransaction(postId: Long, authorId: Long) {
        val storedAuthor: Long? = jdbc.query(
            PreparedStatementCreator { connection -> prepare(connection, LOCK_POST, postId) },
            ResultSetExtractor { row -> if (row.next()) row.getLong("author_id") else null },
        )
        if (storedAuthor == null) {
            throw PostNotFoundException()
        }
        PostOwnership.requireAuthor(storedAuthor, authorId)
        val deletedAt = LocalDateTime.now(clock)
        val updatedAt = LocalDateTime.now(clock)
        val changed = jdbc.update(
            PreparedStatementCreator { connection ->
                prepare(connection, DELETE_POST, deletedAt, updatedAt, postId, authorId)
            },
        )
        if (changed != 1) {
            throw PostNotFoundException()
        }
        // A soft delete does not trigger the search table's ON DELETE CASCADE.
        jdbc.update(PreparedStatementCreator { connection -> prepare(connection, DELETE_SEARCH, postId) })
    }

    private fun prepare(connection: Connection, sql: String, vararg values: Any?): PreparedStatement {
        val statement = connection.prepareStatement(sql)
        try {
            for (index in values.indices) {
                statement.setObject(index + 1, values[index])
            }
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
        private val LOCK_POST = """
            SELECT author_id FROM pawbridge_community.posts
            WHERE post_id = ? AND deleted_at IS NULL
            FOR UPDATE
        """.trimIndent() + "\n"

        private val DELETE_POST = """
            UPDATE pawbridge_community.posts
            SET deleted_at = ?, updated_at = ?
            WHERE post_id = ? AND author_id = ? AND deleted_at IS NULL
        """.trimIndent() + "\n"

        private const val DELETE_SEARCH =
            "DELETE FROM pawbridge_community.post_search_documents WHERE post_id = ?"
    }
}
