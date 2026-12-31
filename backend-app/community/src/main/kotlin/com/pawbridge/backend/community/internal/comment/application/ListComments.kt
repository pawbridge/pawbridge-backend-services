package com.pawbridge.backend.community.internal.comment.application

import com.pawbridge.backend.community.internal.application.authorNames
import com.pawbridge.backend.user.api.UserNicknameQuery

class ListComments(
    private val commentListReader: CommentListReader,
    private val userNicknameQuery: UserNicknameQuery,
) {

    fun read(postId: Long): List<CommentDetails> {
        val comments = commentListReader.findByPostId(postId)
        val names = userNicknameQuery.authorNames(comments.map { it.authorId })
        return comments.map { comment ->
            CommentDetails(
                comment.commentId,
                comment.postId,
                comment.authorId,
                names[comment.authorId],
                comment.content,
                comment.createdAt,
                comment.updatedAt,
            )
        }
    }
}
