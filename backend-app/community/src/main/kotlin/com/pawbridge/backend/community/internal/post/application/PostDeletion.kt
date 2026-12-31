package com.pawbridge.backend.community.internal.post.application

/**
 * 글이 남아 있는지와 작성자를 다시 확인하고, 글과 그 글의 댓글을 한 트랜잭션에서 지운다.
 *
 * 지운 글에 마지막으로 저장돼 있던 사진 주소를 돌려준다. 정상으로 돌아오면 삭제가 이미 커밋된 상태여야 한다.
 * [DeletePost]가 그 뒤에 되돌릴 수 없는 사진 삭제를 한다.
 */
interface PostDeletion {
    fun delete(postId: Long, authorId: Long): List<String?>?
}
