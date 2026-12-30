package com.pawbridge.backend.community.internal.post.application

import com.pawbridge.backend.community.internal.application.CommunityInvalidRequestException
import com.pawbridge.backend.community.internal.application.WriteKind
import com.pawbridge.backend.community.internal.application.WriteRateLimit
import com.pawbridge.backend.community.internal.application.WriteRateLimitExceededException
import com.pawbridge.backend.community.internal.post.domain.PostNotOwnedException
import com.pawbridge.backend.community.support.PhotoBytes
import com.pawbridge.backend.user.api.UserNicknameQuery
import com.pawbridge.backend.user.api.UserNicknameUnavailableException
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.time.Clock
import java.time.LocalDateTime
import java.util.Optional

class UpdatePostTest {
    private val reader = mockk<PostReader>()
    private val remover = mockk<PostMediaRemover>()
    private val uploader = mockk<PostMediaUploader>()
    private val users = mockk<UserNicknameQuery>()
    private val writer = mockk<PostModification>()
    private val writeRateLimit = WriteRateLimit(Clock.systemUTC())
    private val update = UpdatePost(reader, remover, uploader, users, writer, writeRateLimit)
    private val time = LocalDateTime.of(2026, 1, 1, 0, 0)
    private val previous = PostSnapshot(42, 7, "제목", "본문", "MISSING", listOf("https://fixture.invalid/old"), time, time)

    @Test
    fun `다른 작성자의 게시글일 때__관리자로 수정하면__원작성자를 유지하고 같은 저장 경로를 미디어 없이 재사용한다`() {
        // given
        every { reader.findById(any()) } returns Optional.of(previous)
        every { users.findNickname(any()) } returns Optional.of("작성자")
        every { writer.update(any(), any(), any(), any(), any()) } returns previous

        // when
        val result = update.updateAsAdmin(42, "admin edit", null, listOf())

        // then
        assertThat(result.authorId).isEqualTo(7)
        assertThat(result.authorNickname).isEqualTo("작성자")
        verifyOrder {
            reader.findById(42)
            users.findNickname(7)
            writer.update(42, 7, "admin edit", null, null)
        }
        confirmVerified(reader, users, writer, remover, uploader)
    }

    @Test
    fun `파일이 생략되고 필드가 null일 때__수정하면__미디어 없이 null 패치를 넘기고 실종 게시판을 유지한다`() {
        // given
        every { reader.findById(any()) } returns Optional.of(previous)
        every { users.findNickname(any()) } returns Optional.of("작성자")
        every { writer.update(any(), any(), any(), any(), any()) } returns previous

        // when
        val response = update.update(42, 7, null, null, listOf())

        // then
        assertThat(response.authorNickname).isEqualTo("작성자")
        assertThat(response.boardType).isEqualTo("MISSING")
        verify(exactly = 1) { writer.update(42, 7, null, null, null) }
        confirmVerified(remover, uploader)
    }

    @Test
    fun `빈 파일 하나와 명시적 빈 문자열이 있을 때__수정하면__업로드와 조회와 저장과 삭제를 순서대로 한다`() {
        // given
        // 파일을 고르지 않은 HTML 폼을 그대로 제출하면 브라우저가 보내는 모양. 기존 첨부를 모두 비우는 요청이다.
        val file = PostUpload("", "application/octet-stream", 0, PostUpload.Content { ByteArrayInputStream(ByteArray(0)) })

        every { reader.findById(any()) } returns Optional.of(previous)
        justRun { remover.remove(any()) }
        every { uploader.upload(any()) } returns listOf()
        every { users.findNickname(any()) } returns Optional.of("작성자")
        every { writer.update(any(), any(), any(), any(), any()) } returns
            PostSnapshot(42, 7, "", "", "MISSING", listOf(), time, time)

        // when
        val result = update.update(42, 7, "", "", listOf(file))

        // then
        assertThat(result.imageUrls).isEmpty()
        verifyOrder {
            reader.findById(42)
            uploader.upload(listOf(file))
            users.findNickname(7)
            writer.update(42, 7, "", "", listOf())
            remover.remove(previous.imageUrls())
        }
    }

    @Test
    fun `작성자가 다를 때__수정하면__외부 작업과 저장 전에 거부한다`() {
        // given
        every { reader.findById(any()) } returns Optional.of(previous)

        // when
        val thrown = assertThatThrownBy { update.update(42, 8, "수정", null, listOf()) }

        // then
        thrown.isInstanceOf(PostNotOwnedException::class.java)
        confirmVerified(remover, uploader, users, writer)
    }

    @Test
    fun `게시글이 없을 때__수정하면__외부 작업과 저장 전에 404를 던진다`() {
        // given
        every { reader.findById(any()) } returns Optional.empty()

        // when
        val thrown = assertThatThrownBy { update.update(42, 7, "수정", null, listOf()) }

        // then
        thrown.isInstanceOf(PostNotFoundException::class.java)
        confirmVerified(remover, uploader, users, writer)
    }

    @Test
    fun `업로드가 실패할 때__수정하면__저장이나 기존 미디어 삭제 없이 예외를 전파한다`() {
        // given
        val file = PostUpload("a.png", "image/png", 1, PostUpload.Content { PhotoBytes.PNG.inputStream() })
        val failure = IllegalStateException("synthetic upload failure")

        every { reader.findById(any()) } returns Optional.of(previous)
        justRun { remover.remove(any()) }
        every { uploader.upload(any()) } throws failure

        // when
        val thrown = assertThatThrownBy { update.update(42, 7, null, null, listOf(file)) }

        // then
        thrown.isSameAs(failure)
        verify(exactly = 0) { remover.remove(any()) }
        confirmVerified(users, writer)
    }

    @Test
    fun `업로드 뒤 저장이 늦게 거부될 때__수정하면__재시도나 기존 미디어 삭제 없이 예외를 전파한다`() {
        // given
        val file = PostUpload("a.png", "image/png", 1, PostUpload.Content { PhotoBytes.PNG.inputStream() })
        val failure = PostNotFoundException()

        every { reader.findById(any()) } returns Optional.of(previous)
        justRun { remover.remove(any()) }
        every { uploader.upload(any()) } returns listOf("https://fixture.invalid/new")
        every { users.findNickname(any()) } returns Optional.of("작성자")
        every { writer.update(any(), any(), any(), any(), any()) } throws failure

        // when
        val thrown = assertThatThrownBy { update.update(42, 7, null, null, listOf(file)) }

        // then
        thrown.isSameAs(failure)
        verify(exactly = 1) { writer.update(42, 7, null, null, listOf("https://fixture.invalid/new")) }
        verify(exactly = 0) { remover.remove(any()) }
        confirmVerified(writer)
    }

    @Test
    fun `제목이나 본문이 너무 길 때__작성자나 관리자가 수정하면__업로드와 저장 전에 거부한다`() {
        // given
        every { reader.findById(any()) } returns Optional.of(previous)

        // when
        // then
        assertThatThrownBy { update.update(42, 7, "가".repeat(201), null, listOf(photo())) }
            .isInstanceOf(CommunityInvalidRequestException::class.java)
        assertThatThrownBy { update.updateAsAdmin(42, null, "가".repeat(10_001), listOf(photo())) }
            .isInstanceOf(CommunityInvalidRequestException::class.java)
        confirmVerified(remover, uploader, users, writer)
    }

    @Test
    fun `글 작성 한도를 채웠을 때__작성자가 사진을 바꾸면__업로드 전에 거부하고 글만 고치는 것은 받는다`() {
        // given
        repeat(5) { writeRateLimit.count(WriteKind.POST, 7) }
        every { reader.findById(any()) } returns Optional.of(previous)
        every { users.findNickname(any()) } returns Optional.of("작성자")
        every { writer.update(any(), any(), any(), any(), any()) } returns previous

        // when
        val refused = assertThatThrownBy { update.update(42, 7, null, null, listOf(photo())) }
        update.update(42, 7, "글만 수정", null, listOf())

        // then
        refused.isInstanceOf(WriteRateLimitExceededException::class.java)
        verify(exactly = 1) { writer.update(42, 7, "글만 수정", null, null) }
        confirmVerified(remover, uploader)
    }

    @Test
    fun `사진을 다섯 번 바꿨을 때__작성자가 또 바꾸면__거부하고 관리자는 작성자의 횟수와 관계없이 바꾼다`() {
        // given
        every { reader.findById(any()) } returns Optional.of(previous)
        every { uploader.upload(any()) } returns listOf("https://fixture.invalid/new")
        every { users.findNickname(any()) } returns Optional.of("작성자")
        every { writer.update(any(), any(), any(), any(), any()) } returns previous
        justRun { remover.remove(any()) }
        repeat(5) { update.update(42, 7, null, null, listOf(photo())) }

        // when
        val refused = assertThatThrownBy { update.update(42, 7, null, null, listOf(photo())) }
        update.updateAsAdmin(42, null, null, listOf(photo()))

        // then
        refused.isInstanceOf(WriteRateLimitExceededException::class.java)
        verify(exactly = 6) { uploader.upload(any()) }
    }

    @Test
    fun `닉네임이 없을 때__수정하면__미디어 처리 뒤 저장 전에 기존 대체 이름을 쓴다`() {
        // given
        every { reader.findById(any()) } returns Optional.of(previous)
        every { users.findNickname(any()) } returns Optional.empty()
        every { writer.update(any(), any(), any(), any(), any()) } returns previous

        // when
        val result = update.update(42, 7, null, null, listOf())

        // then
        assertThat(result.authorNickname).isEqualTo("사용자7")
    }

    @Test
    fun `닉네임이 빈 문자열일 때__수정하면__기존 동작대로 null 닉네임을 유지한다`() {
        // given
        every { reader.findById(any()) } returns Optional.of(previous)
        every { users.findNickname(any()) } returns Optional.of("")
        every { writer.update(any(), any(), any(), any(), any()) } returns previous

        // when
        val result = update.update(42, 7, null, null, listOf())

        // then
        assertThat(result.authorNickname).isNull()
    }

    @Test
    fun `닉네임 조회 통신이 불가능할 때__수정하면__기존 대체 이름을 쓴다`() {
        // given
        every { reader.findById(any()) } returns Optional.of(previous)
        every { users.findNickname(any()) } throws UserNicknameUnavailableException(IllegalStateException("synthetic"))
        every { writer.update(any(), any(), any(), any(), any()) } returns previous

        // when
        val result = update.update(42, 7, null, null, listOf())

        // then
        assertThat(result.authorNickname).isEqualTo("사용자7")
    }

    private fun photo(): PostUpload =
        PostUpload("a.png", "image/png", PhotoBytes.PNG.size.toLong(), PostUpload.Content { PhotoBytes.PNG.inputStream() })
}
