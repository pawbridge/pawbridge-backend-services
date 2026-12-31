package com.pawbridge.backend.community.internal.post.application

import com.pawbridge.backend.community.internal.post.domain.PostOwnership

class DeletePost(
    private val reader: PostReader,
    private val media: PostMediaRemover,
    private val deletion: PostDeletion,
) {

    fun delete(postId: Long, authorId: Long) {
        val post = reader.findById(postId).orElseThrow { PostNotFoundException() }
        PostOwnership.requireAuthor(post.authorId(), authorId)
        delete(post)
    }

    /** The separately authorized admin route deliberately has no author ownership restriction. */
    fun deleteAsAdmin(postId: Long) {
        delete(reader.findById(postId).orElseThrow { PostNotFoundException() })
    }

    private fun delete(post: PostSnapshot) {
        // Retain the actual post author in the existing locking mutation; no special caller ID bypass is used.
        val imageUrls = deletion.delete(post.postId(), post.authorId())
        // 사진은 글 삭제가 커밋된 뒤에만 지운다. 먼저 지우면 글 삭제가 실패했을 때 글은 남고 사진만 사라진다.
        // 커밋 결과를 알 수 없거나 사진 삭제가 실패하면 파일이 저장소에 남을 수 있다.
        media.remove(imageUrls)
    }
}
