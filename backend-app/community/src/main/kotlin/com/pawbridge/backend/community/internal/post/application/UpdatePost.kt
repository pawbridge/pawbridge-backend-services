package com.pawbridge.backend.community.internal.post.application

import com.pawbridge.backend.community.internal.application.TextLimits
import com.pawbridge.backend.community.internal.application.WriteKind
import com.pawbridge.backend.community.internal.application.WriteRateLimit
import com.pawbridge.backend.community.internal.post.domain.PostOwnership
import com.pawbridge.backend.user.api.UserNicknameQuery
import com.pawbridge.backend.user.api.UserNicknameUnavailableException

class UpdatePost(
    private val reader: PostReader,
    private val remover: PostMediaRemover,
    private val uploader: PostMediaUploader,
    private val users: UserNicknameQuery,
    private val modification: PostModification,
    private val writeRateLimit: WriteRateLimit,
) {

    fun update(
        postId: Long,
        authorId: Long,
        title: String?,
        content: String?,
        files: List<PostUpload>,
    ): PostDetails {
        val previous = reader.findById(postId).orElseThrow { PostNotFoundException() }
        PostOwnership.requireAuthor(previous.authorId(), authorId)
        return update(previous, title, content, files, byAuthor = true)
    }

    /** The separately authorized admin route changes the post without an author ownership check or a write limit. */
    fun updateAsAdmin(postId: Long, title: String?, content: String?, files: List<PostUpload>): PostDetails {
        val previous = reader.findById(postId).orElseThrow { PostNotFoundException() }
        return update(previous, title, content, files, byAuthor = false)
    }

    private fun update(
        previous: PostSnapshot,
        title: String?,
        content: String?,
        files: List<PostUpload>,
        byAuthor: Boolean,
    ): PostDetails {
        TextLimits.requirePost(title, content)
        var imageUrls: List<String>? = null
        // One empty multipart file still requests replacement; the uploader then returns an empty list.
        if (!files.isEmpty()) {
            val photos = PostPhotos.requireAcceptable(files)
            if (byAuthor) {
                writeRateLimit.count(WriteKind.POST, previous.authorId())
            }
            imageUrls = uploader.upload(photos)
        }
        val nickname = nickname(previous.authorId())
        // Reader, media and nickname I/O have finished before the short locking writer transaction.
        // The stored author is post data, never the admin caller's identity. The writer still locks and rechecks it.
        val post = modification.update(previous.postId(), previous.authorId(), title, content, imageUrls)
        // 기존 첨부는 글이 새 첨부로 저장된 뒤에만 지운다. 먼저 지우면 업로드나 저장이 실패했을 때 글의 사진이 사라진다.
        if (imageUrls != null) {
            remover.remove(previous.imageUrls())
        }
        return PostDetails(
            post.postId(),
            post.authorId(),
            nickname,
            post.title(),
            post.content(),
            post.boardType(),
            post.imageUrls(),
            post.createdAt(),
            post.updatedAt(),
        )
    }

    private fun nickname(authorId: Long): String? =
        try {
            val value = users.findNickname(authorId).orElse("사용자" + authorId)
            if (value.isEmpty()) null else value
        } catch (unavailable: UserNicknameUnavailableException) {
            "사용자" + authorId
        }
}
