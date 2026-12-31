package com.pawbridge.backend.community.internal.comment.application

/** 댓글이 남아 있는지와 작성자를 확인하고 지운다. 모두 한 트랜잭션이다. */
interface CommentDeletion {
    fun delete(commentId: Long, authorId: Long)
}
