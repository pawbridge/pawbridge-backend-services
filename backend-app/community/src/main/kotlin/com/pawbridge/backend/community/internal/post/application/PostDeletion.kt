package com.pawbridge.backend.community.internal.post.application

/**
 * Rechecks active state and ownership while atomically deleting the post's DB projections.
 *
 * 정상으로 돌아오면 삭제가 이미 커밋된 상태여야 한다. [DeletePost]가 그 뒤에 되돌릴 수 없는 사진 삭제를 한다.
 */
interface PostDeletion {
    fun delete(postId: Long, authorId: Long)
}
