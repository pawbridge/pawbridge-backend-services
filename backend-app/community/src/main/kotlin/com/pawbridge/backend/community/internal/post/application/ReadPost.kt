package com.pawbridge.backend.community.internal.post.application

import com.pawbridge.backend.community.internal.application.authorName
import com.pawbridge.backend.user.api.UserNicknameQuery

class ReadPost(
    private val postReader: PostReader,
    private val userNicknameQuery: UserNicknameQuery,
) {

    fun read(postId: Long): PostDetails {
        val post = postReader.findById(postId)
            .orElseThrow { PostNotFoundException() }
        return post.details(userNicknameQuery.authorName(post.authorId()))
    }
}
