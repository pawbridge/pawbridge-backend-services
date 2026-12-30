package com.pawbridge.backend.community.internal.post.application

import com.pawbridge.backend.community.internal.application.CommunityInvalidRequestException
import com.pawbridge.backend.community.internal.application.WriteRateLimit
import com.pawbridge.backend.community.internal.application.WriteRateLimitExceededException
import com.pawbridge.backend.community.internal.post.domain.PostBoardNotAllowedException
import com.pawbridge.backend.community.internal.post.domain.PostBoardType
import com.pawbridge.backend.community.internal.post.domain.PostToCreate
import com.pawbridge.backend.community.support.PhotoBytes
import com.pawbridge.backend.community.support.postMediaUploader
import com.pawbridge.backend.community.support.postWriter
import com.pawbridge.backend.community.support.userNicknameQuery
import com.pawbridge.backend.user.api.UserNicknameQuery
import com.pawbridge.backend.user.api.UserNicknameUnavailableException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource
import java.time.Clock
import java.time.LocalDateTime
import java.util.Optional
import java.util.concurrent.atomic.AtomicInteger
import java.util.stream.Stream

class CreatePostTest {
    private val writeRateLimit = WriteRateLimit(Clock.systemUTC())

    @ParameterizedTest
    @EnumSource(value = PostBoardType::class, names = ["PROTECTION", "ADOPTION", "COMMUNICATION"])
    fun `일반 게시판일 때__생성하면__업로드와 닉네임과 저장된 스냅샷으로 응답을 정한다`(
        board: PostBoardType,
    ) {
        // given
        val calls = ArrayList<String>()
        val uploads = listOf(PostUpload("photo.png", "image/png", 3L, PostUpload.Content { PhotoBytes.PNG.inputStream() }))
        val create = CreatePost(
            postMediaUploader { files ->
                assertEquals(uploads, files)
                calls.add("upload")
                URLS
            },
            userNicknameQuery { authorId ->
                assertEquals(listOf("upload"), calls)
                assertEquals(7L, authorId)
                calls.add("nickname")
                Optional.of("반려친구")
            },
            postWriter { post ->
                assertEquals(listOf("upload", "nickname"), calls)
                assertEquals(PostToCreate(7L, "제목", "본문", board, URLS), post)
                calls.add("writer-commit")
                snapshot(post)
            },
            writeRateLimit,
        )

        // when
        val result = create.create(7L, "제목", "본문", board, uploads)

        // then
        assertEquals(listOf("upload", "nickname", "writer-commit"), calls)
        assertEquals(PostDetails(42L, 7L, "반려친구", "제목", "본문", board.name, URLS, NOW, NOW), result)
    }

    @ParameterizedTest
    @EnumSource(value = PostBoardType::class, names = ["MISSING", "REPORT"])
    fun `제보 게시판일 때__생성하면__업로드와 닉네임 조회와 저장 전에 거부한다`(board: PostBoardType) {
        // given
        val create = CreatePost(
            postMediaUploader { throw AssertionError("No media upload") },
            userNicknameQuery { throw AssertionError("No nickname read") },
            postWriter { throw AssertionError("No post write") },
            writeRateLimit,
        )

        // when
        val failure = assertThrows(PostBoardNotAllowedException::class.java) {
            create.create(7L, "제목", "본문", board, listOf())
        }

        // then
        assertEquals("실종·목격 제보는 전용 등록 화면에서 작성해 주세요.", failure.message)
    }

    @ParameterizedTest
    @MethodSource("photos")
    fun `사진일 때__생성하면__보낸 쪽이 적은 형식이 아니라 내용으로 알아낸 형식으로 업로드한다`(
        declaredType: String?,
        content: ByteArray,
        actualType: String,
    ) {
        // given
        val file = PostUpload("pet", declaredType, content.size.toLong(), PostUpload.Content { content.inputStream() })
        val uploaded = ArrayList<PostUpload>()

        // when
        creating(uploaded).create(7L, "제목", "본문", PostBoardType.COMMUNICATION, listOf(file))

        // then
        assertEquals(listOf(file.copy(contentType = actualType)), uploaded)
    }

    @ParameterizedTest
    @MethodSource("notPhotos")
    fun `내용이 사진이 아닐 때__생성하면__적은 형식과 관계없이 업로드 전에 거부한다`(declaredType: String?, content: ByteArray) {
        // given
        val file = PostUpload("pet.png", declaredType, content.size.toLong(), PostUpload.Content { content.inputStream() })

        // when
        // then
        assertThrows(UnsupportedPostMediaException::class.java) {
            rejecting().create(7L, "제목", "본문", PostBoardType.COMMUNICATION, listOf(file))
        }
    }

    @Test
    fun `사진 10장이 모두 10MB이고 빈 파일이 섞였을 때__생성하면__빈 파일은 세지 않고 업로드한다`() {
        // given
        val empty = PostUpload("", "application/octet-stream", 0, PostUpload.Content { throw AssertionError("Must not be opened") })
        val files = List(10) { photo(TEN_MEGABYTES) } + empty
        val uploaded = ArrayList<PostUpload>()

        // when
        creating(uploaded).create(7L, "제목", "본문", PostBoardType.COMMUNICATION, files)

        // then
        assertEquals(files, uploaded)
    }

    @Test
    fun `사진이 11장일 때__생성하면__내용을 열지 않고 거부한다`() {
        // given
        val files = List(11) { unopened(1) }

        // when
        val failure = assertThrows(TooManyPostPhotosException::class.java) {
            rejecting().create(7L, "제목", "본문", PostBoardType.COMMUNICATION, files)
        }

        // then
        assertEquals("사진은 최대 10장까지 올릴 수 있습니다.", failure.message)
    }

    @Test
    fun `사진 하나가 10MB를 넘을 때__생성하면__내용을 열지 않고 거부한다`() {
        // given
        val files = listOf(unopened(1), unopened(TEN_MEGABYTES + 1))

        // when
        val failure = assertThrows(PostPhotoTooLargeException::class.java) {
            rejecting().create(7L, "제목", "본문", PostBoardType.COMMUNICATION, files)
        }

        // then
        assertEquals("사진은 한 장에 10MB까지 올릴 수 있습니다.", failure.message)
    }

    @Test
    fun `제목 200자와 본문 10,000자일 때__생성하면__이모지도 한 글자로 세어 저장한다`() {
        // given
        val title = "😀".repeat(200)
        val content = "😀".repeat(10_000)

        // when
        val result = creating(ArrayList()).create(7L, title, content, PostBoardType.COMMUNICATION, listOf())

        // then
        assertEquals(title, result.title)
        assertEquals(content, result.content)
    }

    @ParameterizedTest
    @CsvSource("201, 1, 제목은 200자까지 쓸 수 있습니다.", "1, 10001, '본문은 10,000자까지 쓸 수 있습니다.'")
    fun `제목이나 본문이 너무 길 때__생성하면__업로드 전에 거부한다`(
        titleLength: Int,
        contentLength: Int,
        message: String,
    ) {
        // given
        val title = "가".repeat(titleLength)
        val content = "가".repeat(contentLength)

        // when
        val failure = assertThrows(CommunityInvalidRequestException::class.java) {
            rejecting().create(7L, title, content, PostBoardType.COMMUNICATION, listOf(photo(1)))
        }

        // then
        assertEquals(message, failure.message)
    }

    @Test
    fun `글 작성 한도를 채웠을 때__사진과 함께 생성하면__업로드 전에 거부한다`() {
        // given
        repeat(5) { creating(ArrayList()).create(7L, "제목", "본문", PostBoardType.COMMUNICATION, listOf()) }

        // when
        // then
        assertThrows(WriteRateLimitExceededException::class.java) {
            rejecting().create(7L, "제목", "본문", PostBoardType.COMMUNICATION, listOf(photo(1)))
        }
    }

    @Test
    fun `받을 수 없는 사진으로 여러 번 거부됐을 때__고쳐서 생성하면__거부된 시도는 세지 않아 저장한다`() {
        // given
        val tooLarge = listOf(unopened(TEN_MEGABYTES + 1))
        repeat(5) {
            assertThrows(PostPhotoTooLargeException::class.java) {
                rejecting().create(7L, "제목", "본문", PostBoardType.COMMUNICATION, tooLarge)
            }
        }

        // when
        val result = creating(ArrayList()).create(7L, "제목", "본문", PostBoardType.COMMUNICATION, listOf(photo(1)))

        // then
        assertEquals(42L, result.postId)
    }

    @Test
    fun `작성자가 없을 때__생성하면__작성자 번호 기반 대체 이름으로 저장을 계속한다`() {
        // given
        val nicknames = userNicknameQuery { Optional.empty() }

        // when
        val result = createWithNickname(nicknames)

        // then
        assertEquals("사용자7", result.authorNickname)
    }

    @Test
    fun `닉네임을 조회할 수 없을 때__생성하면__대체 이름으로 저장을 계속한다`() {
        // given
        val unavailable = userNicknameQuery {
            throw UserNicknameUnavailableException(IllegalStateException("unavailable"))
        }

        // when
        val result = createWithNickname(unavailable)

        // then
        assertEquals("사용자7", result.authorNickname)
    }

    @Test
    fun `닉네임이 빈 문자열일 때__생성하면__기존 동작대로 null로 나타낸다`() {
        // given
        val nicknames = userNicknameQuery { Optional.of("") }

        // when
        val result = createWithNickname(nicknames)

        // then
        assertNull(result.authorNickname)
    }

    @Test
    fun `닉네임과 제목과 본문이 공백일 때__생성하면__기존 공백 값을 그대로 보존한다`() {
        // given
        val nicknames = userNicknameQuery { Optional.of("  \t ") }

        // when
        val result = createWithNickname(nicknames)

        // then
        assertEquals("  \t ", result.authorNickname)
        assertEquals("", result.title)
        assertEquals(" ", result.content)
    }

    @Test
    fun `업로드 후 닉네임 조회가 예상 밖으로 실패할 때__생성하면__저장 전에 예외를 전파한다`() {
        // given
        val failure = IllegalArgumentException("programming failure")
        val create = CreatePost(
            postMediaUploader { URLS },
            userNicknameQuery { throw failure },
            postWriter { throw AssertionError("No write after unexpected nickname failure") },
            writeRateLimit,
        )

        // when
        val thrown = assertThrows(IllegalArgumentException::class.java) {
            create.create(7L, "제목", "본문", PostBoardType.COMMUNICATION, listOf())
        }

        // then
        assertSame(failure, thrown)
    }

    @Test
    fun `업로드가 실패할 때__생성하면__닉네임 조회와 저장을 호출하지 않는다`() {
        // given
        val failure = RuntimeException("partial upload")
        val create = CreatePost(
            postMediaUploader { throw failure },
            userNicknameQuery { throw AssertionError("No nickname read") },
            postWriter { throw AssertionError("No post write") },
            writeRateLimit,
        )

        // when
        val thrown = assertThrows(RuntimeException::class.java) {
            create.create(7L, "제목", "본문", PostBoardType.COMMUNICATION, listOf())
        }

        // then
        assertSame(failure, thrown)
    }

    @Test
    fun `저장 커밋 결과를 알 수 없을 때__생성하면__업로드와 저장을 재시도하지 않고 예외를 전파한다`() {
        // given
        val uploads = AtomicInteger()
        val writes = AtomicInteger()
        val failure = RuntimeException("commit response unavailable")
        val create = CreatePost(
            postMediaUploader {
                uploads.incrementAndGet()
                URLS
            },
            userNicknameQuery { Optional.of("반려친구") },
            postWriter {
                writes.incrementAndGet()
                throw failure
            },
            writeRateLimit,
        )

        // when
        val thrown = assertThrows(RuntimeException::class.java) {
            create.create(7L, "제목", "본문", PostBoardType.COMMUNICATION, listOf())
        }

        // then
        assertSame(failure, thrown)
        assertEquals(1, uploads.get())
        assertEquals(1, writes.get())
    }

    private fun creating(uploaded: MutableList<PostUpload>): CreatePost =
        CreatePost(
            postMediaUploader { files ->
                uploaded.addAll(files.orEmpty())
                URLS
            },
            userNicknameQuery { Optional.of("반려친구") },
            postWriter { post -> snapshot(post) },
            writeRateLimit,
        )

    private fun rejecting(): CreatePost =
        CreatePost(
            postMediaUploader { throw AssertionError("No media upload") },
            userNicknameQuery { throw AssertionError("No nickname read") },
            postWriter { throw AssertionError("No post write") },
            writeRateLimit,
        )

    private fun photo(size: Long): PostUpload =
        PostUpload("pet.png", "image/png", size, PostUpload.Content { PhotoBytes.PNG.inputStream() })

    private fun unopened(size: Long): PostUpload =
        PostUpload("pet.png", "image/png", size, PostUpload.Content { throw AssertionError("Must not be opened") })

    private fun createWithNickname(nicknames: UserNicknameQuery): PostDetails =
        CreatePost(postMediaUploader { listOf() }, nicknames, postWriter { post -> snapshot(post) }, writeRateLimit)
            .create(7L, "", " ", PostBoardType.PROTECTION, listOf())

    private fun snapshot(post: PostToCreate): PostSnapshot =
        PostSnapshot(
            42L,
            post.authorId(),
            post.title(),
            post.content(),
            post.boardType().name,
            post.imageUrls(),
            NOW,
            NOW,
        )

    companion object {
        private const val TEN_MEGABYTES = 10L * 1024 * 1024
        private val NOW: LocalDateTime = LocalDateTime.of(2026, 10, 18, 12, 30, 10, 123456789)
        private val URLS = listOf("https://media.example.test/first.png", "https://media.example.test/second.png")

        @JvmStatic
        fun photos(): Stream<Arguments> =
            Stream.of(
                Arguments.of("image/jpeg", PhotoBytes.JPEG, "image/jpeg"),
                Arguments.of("image/png", PhotoBytes.PNG, "image/png"),
                Arguments.of("image/gif", PhotoBytes.GIF87, "image/gif"),
                Arguments.of("image/gif", PhotoBytes.GIF89, "image/gif"),
                Arguments.of("image/webp", PhotoBytes.WEBP, "image/webp"),
                // 이름만 바꾼 사진은 브라우저가 다른 형식으로 적어 보낸다.
                Arguments.of("image/jpeg", PhotoBytes.PNG, "image/png"),
                Arguments.of("text/plain", PhotoBytes.WEBP, "image/webp"),
                Arguments.of(null, PhotoBytes.JPEG, "image/jpeg"),
            )

        @JvmStatic
        fun notPhotos(): Stream<Arguments> =
            Stream.of(
                Arguments.of("image/png", "<html>".toByteArray()),
                Arguments.of("image/svg+xml", "<svg xmlns=".toByteArray()),
                Arguments.of("image/heic", PhotoBytes.bytes(0, 0, 0, 0x18) + "ftypheic".toByteArray()),
                Arguments.of("video/mp4", PhotoBytes.bytes(0, 0, 0, 0x18) + "ftypmp42".toByteArray()),
                Arguments.of("image/webp", PhotoBytes.riff("AVI ")),
                Arguments.of("image/jpeg", PhotoBytes.JPEG.copyOf(2)),
                Arguments.of("image/png", PhotoBytes.PNG.copyOf(7)),
                Arguments.of("image/gif", "GIF88a".toByteArray()),
                Arguments.of(null, PhotoBytes.bytes(0)),
            )
    }
}
