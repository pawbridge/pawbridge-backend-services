package com.pawbridge.backend.community.internal.post.application

import com.pawbridge.backend.community.internal.application.TextLimits
import com.pawbridge.backend.community.internal.application.WriteKind
import com.pawbridge.backend.community.internal.application.WriteRateLimit
import com.pawbridge.backend.community.internal.application.authorName
import com.pawbridge.backend.community.internal.post.domain.PostOwnership
import com.pawbridge.backend.user.api.UserNicknameQuery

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
        // One empty multipart file still requests replacement; the uploader then returns an empty list.
        val photos = if (files.isEmpty()) null else PostPhotos.requireAcceptable(files)
        if (photos != null && byAuthor) {
            writeRateLimit.count(WriteKind.POST, previous.authorId())
        }
        // 이름을 읽지 못하면 새 사진을 올리기 전에 멈춘다.
        val nickname = users.authorName(previous.authorId())
        val imageUrls = photos?.let { uploader.upload(it) }
        // Reader, media and nickname I/O have finished before the short locking writer transaction.
        // The stored author is post data, never the admin caller's identity. The writer still locks and rechecks it.
        val post = try {
            modification.update(previous.postId(), previous.authorId(), title, content, imageUrls)
        } catch (deleted: PostNotFoundException) {
            // 사진을 올리는 동안 글이 지워진 경우다. 저장되지 않은 것이 확실하므로 새로 올린 사진도 지운다.
            // 다른 실패에는 저장됐는지 알 수 없는 경우가 섞여 있어 지우지 않는다. 저장됐다면 글의 사진이 깨진다.
            if (imageUrls != null) {
                remover.remove(imageUrls)
            }
            throw deleted
        }
        // 기존 첨부는 글이 새 첨부로 저장된 뒤에만 지운다. 먼저 지우면 업로드나 저장이 실패했을 때 글의 사진이 사라진다.
        if (imageUrls != null) {
            remover.remove(previous.imageUrls())
        }
        return post.details(nickname)
    }
}
