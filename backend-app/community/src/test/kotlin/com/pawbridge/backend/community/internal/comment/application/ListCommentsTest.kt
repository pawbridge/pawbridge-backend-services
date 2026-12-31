package com.pawbridge.backend.community.internal.comment.application

import com.pawbridge.backend.user.api.UserNicknameQuery
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifySequence
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

class ListCommentsTest {
    private val commentListReader = mockk<CommentListReader>()
    private val nicknameQuery = mockk<UserNicknameQuery>()
    private val listComments = ListComments(commentListReader, nicknameQuery)

    @Test
    fun `같은 작성자가 반복되는 정렬된 댓글이 있을 때__조회하면__이름을 한 번에 읽어 순서대로 붙인다`() {
        // given
        val first = comment(13L, 7L)
        val second = comment(15L, 9L)
        val third = comment(12L, 7L)

        every { commentListReader.findByPostId(any()) } returns listOf(first, second, third)
        every { nicknameQuery.findNicknames(any()) } returns mapOf(7L to "첫 작성자", 9L to "다른 작성자")

        // when
        val result = listComments.read(42L)

        // then
        assertEquals(
            listOf(details(first, "첫 작성자"), details(second, "다른 작성자"), details(third, "첫 작성자")),
            result,
        )
        verifySequence {
            commentListReader.findByPostId(42L)
            nicknameQuery.findNicknames(listOf(7L, 9L))
        }
    }

    @Test
    fun `댓글 조회가 실패할 때__조회하면__원래 예외로 실패하고 닉네임을 조회하지 않는다`() {
        // given
        val failure = IllegalStateException("comment mapping failed")

        every { commentListReader.findByPostId(any()) } throws failure

        // when
        val thrown = assertThrows(IllegalStateException::class.java) { listComments.read(42L) }

        // then
        assertSame(failure, thrown)
        verify(exactly = 1) { commentListReader.findByPostId(42L) }
        confirmVerified(commentListReader, nicknameQuery)
    }

    private fun details(comment: CommentSnapshot, nickname: String?): CommentDetails =
        CommentDetails(
            comment.commentId,
            comment.postId,
            comment.authorId,
            nickname,
            comment.content,
            comment.createdAt,
            comment.updatedAt,
        )

    private fun comment(commentId: Long, authorId: Long): CommentSnapshot =
        CommentSnapshot(
            commentId,
            42L,
            authorId,
            "댓글 본문 $commentId",
            LocalDateTime.of(2026, 10, 18, 23, 59, 59, 123456000),
            LocalDateTime.of(2026, 10, 19, 0, 0, 1, 654321000),
        )
}
