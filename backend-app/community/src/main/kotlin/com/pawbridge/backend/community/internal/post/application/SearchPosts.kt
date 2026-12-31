package com.pawbridge.backend.community.internal.post.application

import com.pawbridge.backend.community.internal.application.authorNames
import com.pawbridge.backend.user.api.UserNicknameQuery

class SearchPosts(
    private val postSearchReader: PostSearchReader,
    private val userNicknameQuery: UserNicknameQuery,
) {

    fun search(keyword: String?): List<PostDetails> {
        val posts = postSearchReader.search(keyword)
        val names = userNicknameQuery.authorNames(posts.map { it.authorId() })
        return posts.map { post -> post.details(names[post.authorId()]) }
    }
}
