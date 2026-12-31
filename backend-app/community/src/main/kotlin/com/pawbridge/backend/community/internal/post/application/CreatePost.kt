package com.pawbridge.backend.community.internal.post.application

import com.pawbridge.backend.community.internal.application.TextLimits
import com.pawbridge.backend.community.internal.application.WriteKind
import com.pawbridge.backend.community.internal.application.WriteRateLimit
import com.pawbridge.backend.community.internal.application.authorName
import com.pawbridge.backend.community.internal.post.domain.PostBoardType
import com.pawbridge.backend.community.internal.post.domain.PostToCreate
import com.pawbridge.backend.user.api.UserNicknameQuery

class CreatePost(
    private val mediaUploader: PostMediaUploader,
    private val userNicknameQuery: UserNicknameQuery,
    private val writer: PostWriter,
    private val writeRateLimit: WriteRateLimit,
) {

    fun create(
        authorId: Long,
        title: String?,
        content: String?,
        boardType: PostBoardType,
        files: List<PostUpload>?,
    ): PostDetails {
        boardType.requireGeneralPost()
        TextLimits.requirePost(title, content)
        val photos = PostPhotos.requireAcceptable(files)
        // 고치면 받을 수 있는 요청은 세지 않도록 입력 확인 뒤, 저장소에 사진이 쌓이지 않도록 업로드 전에 센다.
        writeRateLimit.count(WriteKind.POST, authorId)
        // 이름을 읽지 못하면 사진을 올리기 전에 멈춘다. 나중에 읽으면 글은 없고 사진만 저장소에 남는다.
        val nickname = userNicknameQuery.authorName(authorId)
        val imageUrls = mediaUploader.upload(photos)
        // Each adapter owns its short transaction; uploads never hold a DB connection.
        val post = writer.create(PostToCreate(authorId, title, content, boardType, imageUrls))
        return post.details(nickname)
    }
}
