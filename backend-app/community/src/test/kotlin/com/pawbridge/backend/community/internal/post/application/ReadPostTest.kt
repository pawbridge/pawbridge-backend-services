package com.pawbridge.backend.community.internal.post.application

import com.pawbridge.backend.community.support.postReader
import com.pawbridge.backend.community.support.userNicknameQuery
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import java.util.Optional

class ReadPostTest {
    @Test
    fun `게시글과 닉네임이 있을 때__조회하면__게시글 필드를 그대로 담은 상세를 돌려준다`() {
        // given
        val post = createPost()
        val readPost = ReadPost(
            postReader { postId ->
                assertEquals(post.postId(), postId)
                Optional.of(post)
            },
            userNicknameQuery { authorIds ->
                assertEquals(listOf(post.authorId()), authorIds)
                mapOf(post.authorId() to "반려친구")
            },
        )

        // when
        val details = readPost.read(post.postId())

        // then
        assertEquals(
            PostDetails(
                post.postId(),
                post.authorId(),
                "반려친구",
                post.title(),
                post.content(),
                post.boardType(),
                post.imageUrls(),
                post.createdAt(),
                post.updatedAt(),
            ),
            details,
        )
    }

    @Test
    fun `게시글이 없을 때__조회하면__찾을 수 없음 예외를 던지고 닉네임을 조회하지 않는다`() {
        // given
        val readPost = ReadPost(
            postReader { Optional.empty() },
            userNicknameQuery { throw AssertionError("Nickname lookup must follow a successful post lookup") },
        )

        // when
        val thrown = assertThrows(PostNotFoundException::class.java) { readPost.read(-1L) }

        // then
        assertEquals(PostNotFoundException::class.java, thrown.javaClass)
    }

    @Test
    fun `게시글 조회가 실패할 때__조회하면__닉네임 조회 전에 예외를 그대로 전파한다`() {
        // given
        val failure = IllegalStateException("post mapping failed")
        val readPost = ReadPost(
            postReader { throw failure },
            userNicknameQuery { throw AssertionError("Nickname lookup must follow a successful post lookup") },
        )

        // when
        val thrown = assertThrows(IllegalStateException::class.java) { readPost.read(42L) }

        // then
        assertSame(failure, thrown)
    }

    @Test
    fun `이름을 읽지 못할 때__조회하면__기본 이름으로 가리지 않고 예외를 전파한다`() {
        // given
        val failure = IllegalStateException("synthetic")
        val readPost = ReadPost(postReader { Optional.of(createPost()) }, userNicknameQuery { throw failure })

        // when
        val thrown = assertThrows(IllegalStateException::class.java) { readPost.read(42L) }

        // then
        assertSame(failure, thrown)
    }

    private fun createPost(): PostSnapshot =
        PostSnapshot(
            42L,
            7L,
            "함께 찾아주세요",
            "게시글 본문",
            "MISSING",
            listOf("https://example.test/한글.png", null, "https://example.test/한글.png"),
            LocalDateTime.of(2026, 10, 18, 23, 59, 59, 123456000),
            LocalDateTime.of(2026, 10, 19, 0, 0, 1, 654321000),
        )
}
