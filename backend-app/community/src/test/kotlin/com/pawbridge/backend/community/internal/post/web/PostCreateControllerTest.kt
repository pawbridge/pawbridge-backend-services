package com.pawbridge.backend.community.internal.post.web

import com.pawbridge.backend.community.internal.application.WriteRateLimit
import com.pawbridge.backend.community.internal.post.application.CreatePost
import com.pawbridge.backend.community.internal.post.application.PostMediaRemover
import com.pawbridge.backend.community.internal.post.application.PostSnapshot
import com.pawbridge.backend.community.internal.post.domain.PostBoardNotAllowedException
import com.pawbridge.backend.community.internal.post.domain.PostBoardType
import com.pawbridge.backend.community.support.PhotoBytes
import com.pawbridge.backend.community.support.postMediaUploader
import com.pawbridge.backend.community.support.postWriter
import com.pawbridge.backend.community.support.contactMemberQuery
import com.pawbridge.backend.user.api.ContactMember
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.springframework.web.multipart.MultipartFile
import java.time.Clock
import java.time.LocalDateTime

class PostCreateControllerTest {
    private val media = mockk<PostMediaRemover>()
    @Test
    fun `멀티파트 미디어가 있을 때__글을 작성하면__형식을 확인하느라 앞부분을 읽어도 업로더는 처음부터 전체를 읽는다`() {
        // given
        val file = mockk<MultipartFile>()

        every { file.originalFilename } returns "photo.png"
        every { file.contentType } returns "image/png"
        every { file.size } returns PhotoBytes.PNG.size.toLong()
        every { file.inputStream } answers { PhotoBytes.PNG.inputStream() }

        val useCase = CreatePost(
            postMediaUploader { files ->
                assertEquals(1, files!!.size)
                assertEquals("photo.png", files.first().originalFilename)
                assertEquals("image/png", files.first().contentType)
                assertEquals(PhotoBytes.PNG.size.toLong(), files.first().size)
                assertArrayEquals(PhotoBytes.PNG, files.first().content.open().readAllBytes())
                listOf("https://example.test/photo.png")
            },
            media,
            contactMemberQuery { ContactMember(7L, "합성 회원", true, false) },
            postWriter { post ->
                assertEquals(7L, post.authorId())
                PostSnapshot(
                    42L,
                    post.authorId(),
                    post.title(),
                    post.content(),
                    post.boardType().name,
                    post.imageUrls(),
                    LocalDateTime.of(2026, 10, 18, 12, 0),
                    LocalDateTime.of(2026, 10, 18, 12, 0),
                )
            },
            WriteRateLimit(Clock.systemUTC()),
        )

        // when
        val response = PostCreateController(useCase).create(
            "제목",
            "본문",
            PostBoardType.PROTECTION,
            arrayOf(file),
            7L,
        )

        // then
        assertEquals(200, response.code)
        assertEquals("게시글이 생성되었습니다.", response.message)
        verify(exactly = 2) { file.inputStream }
    }

    @Test
    fun `금지된 게시판에 파일이 있을 때__생성하면__파일 스트림을 열지 않는다`() {
        // given
        val file = mockk<MultipartFile>()

        every { file.originalFilename } returns "photo.png"
        every { file.contentType } returns "image/png"
        every { file.size } returns 3L

        val useCase = CreatePost(
            postMediaUploader { throw AssertionError("No upload") },
            media,
            contactMemberQuery { throw AssertionError("No nickname read") },
            postWriter { throw AssertionError("No write") },
            WriteRateLimit(Clock.systemUTC()),
        )

        // when
        val thrown = assertThrows(PostBoardNotAllowedException::class.java) {
            PostCreateController(useCase).create("제목", "본문", PostBoardType.MISSING, arrayOf(file), 7L)
        }

        // then
        assertEquals(PostBoardNotAllowedException::class.java, thrown.javaClass)
        verify(exactly = 0) { file.inputStream }
    }
}
