package com.pawbridge.backend.community.internal.post.infrastructure

import com.fasterxml.jackson.databind.ObjectMapper
import com.pawbridge.backend.community.internal.post.application.PostDeletion
import com.pawbridge.backend.community.internal.post.application.PostNotFoundException
import com.pawbridge.backend.community.internal.post.domain.PostOwnership
import org.springframework.jdbc.core.JdbcOperations
import org.springframework.jdbc.core.ResultSetExtractor
import org.springframework.jdbc.core.RowMapper
import org.springframework.transaction.support.TransactionOperations

class JdbcPostDeletion(
    private val jdbc: JdbcOperations,
    private val transactions: TransactionOperations,
    private val objectMapper: ObjectMapper,
) : PostDeletion {

    override fun delete(postId: Long, authorId: Long): List<String?>? =
        transactions.execute {
            // 글을 잠그면 저장 중인 댓글이 끝나기를 기다리고, 그 뒤의 댓글은 글이 없어 거부된다(JdbcCommentWriter).
            val storedAuthor = jdbc.query(LOCK_POST, RowMapper { row, _ -> row.getLong("author_id") }, postId)
                .firstOrNull() ?: throw PostNotFoundException()
            PostOwnership.requireAuthor(storedAuthor, authorId)
            jdbc.update(DELETE_COMMENTS, postId)
            // 검색 문서는 외래키(ON DELETE CASCADE)로 함께 지워진다.
            jdbc.query(
                DELETE_POST,
                ResultSetExtractor { rows ->
                    rows.next()
                    objectMapper.readPostImageUrls(rows.getString("image_urls"))
                },
                postId,
            )
        }

    private companion object {
        private const val LOCK_POST =
            "SELECT author_id FROM pawbridge_community.posts WHERE post_id = ? AND deleted_at IS NULL FOR UPDATE"
        private const val DELETE_COMMENTS = "DELETE FROM pawbridge_community.comments WHERE post_id = ?"
        private const val DELETE_POST = "DELETE FROM pawbridge_community.posts WHERE post_id = ? RETURNING image_urls"
    }
}
