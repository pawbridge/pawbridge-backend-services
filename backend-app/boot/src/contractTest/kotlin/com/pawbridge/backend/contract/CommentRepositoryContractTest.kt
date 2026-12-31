package com.pawbridge.backend.contract

import com.fasterxml.jackson.databind.ObjectMapper
import com.pawbridge.backend.community.internal.application.ActiveMemberLock
import com.pawbridge.backend.community.internal.application.MemberInactiveException
import com.pawbridge.backend.community.internal.comment.application.CommentNotFoundException
import com.pawbridge.backend.community.internal.comment.application.UnsupportedCommentCharactersException
import com.pawbridge.backend.community.internal.comment.domain.CommentNotOwnedException
import com.pawbridge.backend.community.internal.comment.infrastructure.JdbcCommentDeletion
import com.pawbridge.backend.community.internal.comment.infrastructure.JdbcCommentReader
import com.pawbridge.backend.community.internal.comment.infrastructure.JdbcCommentWriter
import com.pawbridge.backend.community.internal.post.application.PostNotFoundException
import com.pawbridge.backend.community.internal.post.infrastructure.JdbcPostDeletion
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.support.TransactionTemplate

/** The comment repositories called directly: insert, content update, delete and the two reads. */
class CommentRepositoryContractTest : CommentContractTestBase() {
    @Autowired
    @Qualifier("writeJdbc")
    private lateinit var write: JdbcTemplate

    @Autowired
    @Qualifier("writeTransaction")
    private lateinit var writeTx: TransactionTemplate

    @Autowired
    @Qualifier("readJdbc")
    private lateinit var read: JdbcTemplate

    @Autowired
    @Qualifier("readOnlyTransaction")
    private lateinit var readTx: TransactionTemplate

    @Autowired
    private lateinit var activeMembers: ActiveMemberLock

    /** 10:02 in Korea, 01:02 in UTC: what is stored must be the Korean wall clock in every JVM zone. */
    private val clock: Clock = Clock.fixed(Instant.parse("2026-03-05T01:02:03.456789Z"), ZoneId.of("Asia/Seoul"))
    private lateinit var writer: JdbcCommentWriter
    private lateinit var reader: JdbcCommentReader

    @BeforeEach
    fun build() {
        seedUser(AUTHOR, "댓글 작성자")
        seedUser(OTHER, "댓글 타인")
        seedPost(POST, AUTHOR)
        seedPost(POST + 1, AUTHOR)
        writer = JdbcCommentWriter(write, writeTx, clock, activeMembers)
        reader = JdbcCommentReader(read, readTx)
    }

    @Test
    @Tag("timezone-sensitive")
    fun `게시글과 내용일 때__작성하면__행이 생기고 전체 정밀도의 시각과 식별자를 돌려준다`() {
        // given
        // when
        val saved = writer.create(POST, AUTHOR, "첫 댓글")
        val stored = commentRow(saved.commentId)

        // then
        assertThat(saved.createdAt).isEqualTo(LocalDateTime.of(2026, 3, 5, 10, 2, 3, 456_789_000))
        assertThat(saved.updatedAt).isEqualTo(saved.createdAt)
        assertThat(stored.get("post_id").asLong()).isEqualTo(POST)
        assertThat(stored.get("author_id").asLong()).isEqualTo(AUTHOR)
        assertThat(stored.get("content").asText()).isEqualTo("첫 댓글")
        assertThat(stored.get("created_at").asText()).isEqualTo("2026-03-05T10:02:03.456789")
        assertThat(stored.get("deleted_at").isNull).isTrue()
    }

    @Test
    fun `네 바이트 문자가 들어 있을 때__작성하거나 수정하면__문자 변환 예외이고 행은 그대로다`() {
        // given
        val id = writer.create(POST, AUTHOR, "원래 내용").commentId

        // when
        // then
        assertNoSideEffects {
            assertThatThrownBy { writer.create(POST, AUTHOR, "이모지 😀") }.isInstanceOf(UnsupportedCommentCharactersException::class.java)
            assertThatThrownBy { writer.update(id, "이모지 😀") }.isInstanceOf(UnsupportedCommentCharactersException::class.java)
        }
    }

    @Test
    @Tag("timezone-sensitive")
    fun `활성 댓글일 때__내용을 수정하면__내용과 수정 시각만 바뀌고 다른 댓글은 그대로다`() {
        // given
        val id = writer.create(POST, AUTHOR, "수정 전").commentId
        val other = writer.create(POST, OTHER, "다른 댓글").commentId
        execute("UPDATE pawbridge_community.comments SET updated_at = '2025-01-01 00:00:00'")
        val otherBefore = commentRow(other)

        // when
        writer.update(id, "수정 후")
        val stored = commentRow(id)

        // then
        assertThat(stored.get("content").asText()).isEqualTo("수정 후")
        assertThat(stored.get("updated_at").asText()).isEqualTo("2026-03-05T10:02:03.456789")
        assertThat(stored.get("created_at").asText()).isEqualTo("2026-03-05T10:02:03.456789")
        assertThat(commentRow(other)).isEqualTo(otherBefore)
        assertThatThrownBy { writer.update(COMMENT_BASE + 99, "없음") }.isInstanceOf(CommentNotFoundException::class.java)
    }

    @Test
    fun `글이 없거나 숨겨져 있을 때__작성하면__글이 없다고 하고 댓글을 남기지 않는다`() {
        // given
        execute("UPDATE pawbridge_community.posts SET deleted_at = now() WHERE post_id = ?", POST + 1)

        // when
        // then
        assertNoSideEffects {
            assertThatThrownBy { writer.create(POST + 1, AUTHOR, "숨긴 글") }.isInstanceOf(PostNotFoundException::class.java)
            assertThatThrownBy { writer.create(POST + 99, AUTHOR, "없는 글") }.isInstanceOf(PostNotFoundException::class.java)
        }
    }

    @Test
    fun `다른 곳에서 작성자를 정리하는 중일 때__작성하면__끝나기를 기다렸다가 거부하고 댓글을 남기지 않는다`() {
        // given
        execute("INSERT INTO pawbridge_community.private_note_members(member_id) VALUES (?)", AUTHOR)

        // when
        val failure = whileUncommitted(
            "SELECT 1 FROM pawbridge_community.private_note_members WHERE member_id = $AUTHOR FOR UPDATE",
            "INSERT INTO pawbridge_user.contact_deletions(user_id) VALUES ($AUTHOR)",
        ) { catchThrowable { writer.create(POST, AUTHOR, "탈퇴 중에 저장되는 댓글") } }

        // then
        assertThat(failure).isInstanceOf(MemberInactiveException::class.java)
        assertThat(ids()).isEmpty()
    }

    @Test
    fun `다른 곳에서 글을 지우는 중일 때__작성하면__끝나기를 기다렸다가 글이 없다고 하고 댓글을 남기지 않는다`() {
        // given
        // when
        val failure = whileUncommitted("DELETE FROM pawbridge_community.posts WHERE post_id = $POST") {
            catchThrowable { writer.create(POST, AUTHOR, "지워지는 글의 댓글") }
        }

        // then
        assertThat(failure).isInstanceOf(PostNotFoundException::class.java)
        assertThat(count("SELECT count(*) FROM pawbridge_community.comments WHERE post_id = ?", POST)).isZero()
    }

    @Test
    fun `다른 곳에서 댓글을 저장하는 중일 때__글을 삭제하면__끝나기를 기다렸다가 그 댓글까지 지운다`() {
        // given
        val deletion = JdbcPostDeletion(write, writeTx, ObjectMapper())

        // when
        whileUncommitted(
            "SELECT 1 FROM pawbridge_community.posts WHERE post_id = $POST FOR KEY SHARE",
            "INSERT INTO pawbridge_community.comments(post_id,author_id,content,created_at,updated_at) VALUES ($POST,$OTHER,'저장 중',now(),now())",
        ) { deletion.delete(POST, AUTHOR) }

        // then
        assertThat(count("SELECT count(*) FROM pawbridge_community.comments WHERE post_id = ?", POST)).isZero()
    }

    @Test
    fun `작성자의 활성 댓글일 때__삭제하면__그 댓글만 지우고 남의 댓글과 없는 댓글과 이미 지운 댓글은 거부한다`() {
        // given
        val id = writer.create(POST, AUTHOR, "삭제 대상").commentId
        val other = writer.create(POST, OTHER, "다른 댓글").commentId
        val deletion = JdbcCommentDeletion(write, writeTx)

        // when
        assertNoSideEffects {
            assertThatThrownBy { deletion.delete(id, OTHER) }.isInstanceOf(CommentNotOwnedException::class.java)
        }
        deletion.delete(id, AUTHOR)

        // then
        assertThat(ids()).isEqualTo(listOf(other))
        assertThatThrownBy { deletion.delete(id, AUTHOR) }.isInstanceOf(CommentNotFoundException::class.java)
        assertThatThrownBy { deletion.delete(COMMENT_BASE + 99, AUTHOR) }.isInstanceOf(CommentNotFoundException::class.java)
    }

    @Test
    fun `다른 곳에서 같은 댓글을 지우는 중일 때__삭제하거나 수정하면__끝나기를 기다렸다가 댓글이 없다고 한다`() {
        // given
        val deletion = JdbcCommentDeletion(write, writeTx)

        // when
        // then
        for (act in listOf<(Long) -> Unit>({ deletion.delete(it, AUTHOR) }, { writer.update(it, "늦은 수정") })) {
            val id = writer.create(POST, AUTHOR, "동시에 지울 댓글").commentId
            val failure = whileUncommitted("DELETE FROM pawbridge_community.comments WHERE comment_id = $id") { catchThrowable { act(id) } }
            assertThat(failure).isInstanceOf(CommentNotFoundException::class.java)
        }
    }

    @Test
    @Tag("timezone-sensitive")
    fun `삭제된 댓글이 섞여 있을 때__단건과 게시글별로 읽으면__활성 댓글만 최신순으로 준다`() {
        // given
        seedComment(COMMENT_BASE + 1, POST, AUTHOR, "오래된", createdAt = "2025-01-01 00:00:01")
        seedComment(COMMENT_BASE + 2, POST, OTHER, "최신", createdAt = "2025-01-01 00:00:03")
        seedComment(COMMENT_BASE + 3, POST, AUTHOR, "삭제", createdAt = "2025-01-01 00:00:05", deletedAt = "2025-02-01 00:00:00")
        seedComment(COMMENT_BASE + 4, POST + 1, AUTHOR, "다른 글", createdAt = "2025-01-01 00:00:02")

        // when
        val list = reader.findByPostId(POST)
        val one = reader.findById(COMMENT_BASE + 1)

        // then
        assertThat(list.map { it.commentId }).isEqualTo(listOf(COMMENT_BASE + 2, COMMENT_BASE + 1))
        assertThat(list.map { it.content }).isEqualTo(listOf("최신", "오래된"))
        assertThat(one.get().authorId).isEqualTo(AUTHOR)
        assertThat(one.get().createdAt).isEqualTo(LocalDateTime.of(2025, 1, 1, 0, 0, 1))
        assertThat(reader.findById(COMMENT_BASE + 3)).isEmpty
        assertThat(reader.findByPostId(POST + 9)).isEmpty()
    }

    private fun ids(): List<Long> =
        ContractPostgres.admin.queryForList("SELECT comment_id FROM pawbridge_community.comments ORDER BY comment_id", Long::class.java)

    private companion object {
        const val AUTHOR = 9_922_001L
        const val OTHER = 9_922_002L
        const val POST = 9_922_100L
        const val COMMENT_BASE = 9_922_200L
    }
}
