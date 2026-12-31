package com.pawbridge.backend.community.internal.post.application

import com.pawbridge.backend.community.internal.application.authorNames
import com.pawbridge.backend.user.api.UserNicknameQuery

class ListPostsForAdmin(
    private val posts: PostPageReader,
    private val userNicknameQuery: UserNicknameQuery,
) {

    fun read(request: PostPageReader.Request): Page {
        val page = posts.findPage(request)
        val names = userNicknameQuery.authorNames(page.content().map { it.authorId() })
        return Page(page.content().map { post -> post.details(names[post.authorId()]) }, page.total())
    }

    // A Java record whose compact constructor copies `content` with List.copyOf (immutable, rejects nulls).
    class Page(
        content: List<PostDetails>,
        private val total: Long,
    ) {
        private val content: List<PostDetails> = java.util.List.copyOf(content)

        fun content(): List<PostDetails> = content

        fun total(): Long = total

        override fun equals(other: Any?): Boolean =
            other is Page && content == other.content && total == other.total

        override fun hashCode(): Int {
            var result = content.hashCode()
            result = 31 * result + total.hashCode()
            return result
        }

        override fun toString(): String = "Page[content=$content, total=$total]"
    }
}
