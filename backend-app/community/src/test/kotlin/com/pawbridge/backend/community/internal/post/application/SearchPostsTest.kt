package com.pawbridge.backend.community.internal.post.application

import com.pawbridge.backend.user.api.UserNicknameQuery
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import io.mockk.verifySequence
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

class SearchPostsTest {
    private val postSearchReader = mockk<PostSearchReader>()
    private val nicknameQuery = mockk<UserNicknameQuery>()
    private val searchPosts = SearchPosts(postSearchReader, nicknameQuery)

    @Test
    fun `같은 작성자의 글이 섞여 정렬되어 있을 때__검색하면__이름을 한 번에 읽어 순서대로 채운다`() {
        // given
        val first = post(42L, 7L)
        val second = post(41L, 9L)
        val third = post(40L, 7L)

        every { postSearchReader.search("지산이를") } returns listOf(first, second, third)
        every { nicknameQuery.findNicknames(any()) } returns mapOf(7L to "첫 작성자", 9L to "다른 작성자")

        // when
        val result = searchPosts.search("지산이를")

        // then
        assertEquals(
            listOf(details(first, "첫 작성자"), details(second, "다른 작성자"), details(third, "첫 작성자")),
            result,
        )
        verifySequence {
            postSearchReader.search("지산이를")
            nicknameQuery.findNicknames(listOf(7L, 9L))
        }
    }

    @Test
    fun `게시글 조회가 실패할 때__검색하면__원래 예외를 던지고 닉네임을 조회하지 않는다`() {
        // given
        val failure = IllegalStateException("post mapping failed")

        every { postSearchReader.search("지산이를") } throws failure

        // when
        val thrown = assertThrows(IllegalStateException::class.java) { searchPosts.search("지산이를") }

        // then
        assertSame(failure, thrown)
        confirmVerified(nicknameQuery)
    }

    private fun details(post: PostSnapshot, nickname: String?): PostDetails =
        PostDetails(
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

    private fun post(postId: Long, authorId: Long): PostSnapshot =
        PostSnapshot(
            postId,
            authorId,
            "함께 찾아주세요 $postId",
            "게시글 본문 $postId",
            "MISSING",
            listOf("https://example.test/한글.png", null, "https://example.test/한글.png"),
            LocalDateTime.of(2026, 10, 18, 23, 59, 59, 123456000),
            LocalDateTime.of(2026, 10, 19, 0, 0, 1, 654321000),
        )
}
