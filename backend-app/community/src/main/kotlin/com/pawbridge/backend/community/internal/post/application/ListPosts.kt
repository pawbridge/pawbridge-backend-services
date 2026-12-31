package com.pawbridge.backend.community.internal.post.application

import com.pawbridge.backend.community.internal.application.authorNames
import com.pawbridge.backend.user.api.UserNicknameQuery

class ListPosts(
    private val postListReader: PostListReader,
    private val userNicknameQuery: UserNicknameQuery,
) {

    fun read(): List<PostDetails> {
        val posts = postListReader.findAll()
        val names = userNicknameQuery.authorNames(posts.map { it.authorId() })
        return posts.map { post -> post.details(names[post.authorId()]) }
    }
}
