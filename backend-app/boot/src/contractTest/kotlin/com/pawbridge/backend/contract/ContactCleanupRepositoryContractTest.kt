package com.pawbridge.backend.contract

import com.fasterxml.jackson.databind.ObjectMapper
import com.pawbridge.backend.community.internal.application.ActiveMemberLock
import com.pawbridge.backend.community.internal.application.MemberInactiveException
import com.pawbridge.backend.community.internal.note.infrastructure.JdbcContactMemberCleanupStore
import com.pawbridge.backend.community.internal.post.application.PostMediaRemover
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.support.TransactionTemplate

/** Removing a member from private notes and chats and deleting what the member wrote: what stays for the counterpart, what goes, and the rollback. */
class ContactCleanupRepositoryContractTest : ApiContractTestBase() {
    @Autowired
    @Qualifier("writeJdbc")
    private lateinit var write: JdbcTemplate

    @Autowired
    @Qualifier("writeTransaction")
    private lateinit var writeTx: TransactionTemplate

    @Autowired
    private lateinit var mapper: ObjectMapper

    @Autowired
    private lateinit var activeMembers: ActiveMemberLock

    private val media = mockk<PostMediaRemover>(relaxed = true)
    private val pushed = ArrayList<Long>()
    private lateinit var store: JdbcContactMemberCleanupStore
    private val sharedNote = UUID.randomUUID()
    private val ownNote = UUID.randomUUID()
    private val sharedRoom = UUID.randomUUID()
    private val ownRoom = UUID.randomUUID()

    @BeforeEach
    fun seed() {
        pushed.clear()
        store = JdbcContactMemberCleanupStore(write, writeTx, mapper, media) { pushed.add(it) }
        for (member in listOf(GONE, STAYS)) {
            execute("INSERT INTO pawbridge_community.private_note_members(member_id) VALUES (?)", member)
        }
        seedNote(sharedNote, GONE, STAYS, both = true)
        seedNote(ownNote, GONE, STAYS, both = false)
        execute("UPDATE pawbridge_community.private_notes SET context_type = 'POST', context_id = 5")
        execute(
            "INSERT INTO pawbridge_community.private_note_requests(sender_id, request_id, request_hash, note_id, created_at) " +
                "VALUES (?, gen_random_uuid(), ?, ?, now())",
            GONE, "h".repeat(64), sharedNote,
        )
        execute(
            "INSERT INTO pawbridge_community.private_note_requests(sender_id, request_id, request_hash, note_id, created_at) " +
                "VALUES (?, gen_random_uuid(), ?, ?, now())",
            STAYS, "k".repeat(64), sharedNote,
        )
        seedRoom(sharedRoom, GONE, STAYS)
        seedRoom(ownRoom, GONE, null)
    }

    @Test
    fun `쪽지와 채팅을 가진 회원일 때__제거하면__상대에게 남는 데이터는 익명으로 남기고 나머지는 지우며 커밋 뒤에 한 번 알린다`() {
        // given
        var guarded = 0

        // when
        store.remove(GONE) { guarded++ }

        // then
        assertThat(guarded).isOne()
        assertThat(pushed).isEqualTo(listOf(GONE))
        assertThat(count("SELECT count(*) FROM pawbridge_community.private_note_members WHERE member_id = ?", GONE)).isZero()
        assertThat(count("SELECT count(*) FROM pawbridge_community.private_note_members WHERE member_id = ?", STAYS)).isOne()
        assertThat(scalar("SELECT coalesce(sender_id::text, 'null') || ':' || coalesce(context_type, 'null') FROM pawbridge_community.private_notes WHERE note_id = ?", sharedNote))
            .`as`("Still read by the counterpart, no longer tied to the removed member or a context").isEqualTo("null:null")
        assertThat(count("SELECT count(*) FROM pawbridge_community.private_note_mailboxes WHERE note_id = ? AND member_id = ?", sharedNote, STAYS)).isOne()
        assertThat(count("SELECT count(*) FROM pawbridge_community.private_notes WHERE note_id = ?", ownNote)).`as`("No mailbox left").isZero()
        assertThat(scalar("SELECT request_hash FROM pawbridge_community.private_note_requests WHERE sender_id = ?", STAYS))
            .`as`("The counterpart's replay key no longer matches the withdrawn note's content").isNull()
        assertThat(count("SELECT count(*) FROM pawbridge_community.member_chat_room_members WHERE member_id = ?", GONE)).isZero()
        assertThat(count("SELECT count(*) FROM pawbridge_community.member_chat_requests WHERE sender_id = ?", GONE)).isZero()
        assertThat(scalar("SELECT sender_id FROM pawbridge_community.member_chat_messages WHERE room_id = ?", sharedRoom)).isNull()
        assertThat(scalar("SELECT coalesce(first_member_id::text, 'null') || ':' || second_member_id FROM pawbridge_community.member_chat_rooms WHERE room_id = ?", sharedRoom))
            .isEqualTo("null:$STAYS")
        assertThat(count("SELECT count(*) FROM pawbridge_community.member_chat_rooms WHERE room_id = ?", ownRoom)).`as`("An empty room is removed").isZero()
    }

    @Test
    fun `글과 댓글과 제보를 쓴 회원일 때__제거하면__숨겨 둔 것까지 지우고 커밋 뒤에 사진을 지우며 남의 글은 남긴다`() {
        // given
        seedPost(POST, GONE, imageUrls = "[\"p1\",\"p2\"]")
        seedPost(POST + 1, GONE, imageUrls = "[\"p3\"]", deletedAt = "2026-01-01 00:00:00")
        seedPost(POST + 2, STAYS, imageUrls = "[\"kept\"]")
        seedComment(COMMENT, POST, STAYS)
        seedComment(COMMENT + 1, POST + 2, GONE)
        seedComment(COMMENT + 2, POST + 2, GONE, deletedAt = "2026-01-01 00:00:00")
        seedComment(COMMENT + 3, POST + 2, STAYS)
        seedReport(REPORT, GONE, "[\"r1\"]")
        seedReport(REPORT + 1, STAYS, "[\"r2\"]")
        var postsWhenRemoving = -1L
        every { media.remove(any()) } answers {
            postsWhenRemoving = count("SELECT count(*) FROM pawbridge_community.posts WHERE author_id = ?", GONE)
        }

        // when
        store.remove(GONE) {}

        // then
        assertThat(ids("posts", "post_id")).isEqualTo(listOf(POST + 2))
        assertThat(ids("comments", "comment_id")).isEqualTo(listOf(COMMENT + 3))
        assertThat(ids("animal_reports", "report_id")).isEqualTo(listOf(REPORT + 1))
        assertThat(postsWhenRemoving).`as`("다른 연결에서도 글이 이미 없다").isZero()
        verify(exactly = 1) { media.remove(match { it?.toSet() == setOf("p1", "p2", "p3", "r1") && it.size == 4 }) }
    }

    @Test
    fun `다른 회원이 댓글을 저장하는 중일 때__제거하면__끝나기를 기다렸다가 그 댓글까지 지운다`() {
        // given
        seedPost(POST, GONE)

        // when
        whileUncommitted(
            "SELECT 1 FROM pawbridge_community.posts WHERE post_id = $POST FOR KEY SHARE",
            "INSERT INTO pawbridge_community.comments(post_id,author_id,content,created_at,updated_at) VALUES ($POST,$STAYS,'저장 중',now(),now())",
        ) { store.remove(GONE) {} }

        // then
        assertThat(ids("comments", "comment_id")).isEmpty()
    }

    @Test
    fun `정리가 도는 중일 때__그 회원이 새로 쓰면__정리가 끝나기를 기다렸다가 탈퇴한 회원으로 거부한다`() {
        // given
        seedUser(GONE, "탈퇴 회원")
        execute("INSERT INTO pawbridge_user.contact_deletions(user_id) VALUES (?)", GONE)
        val executor = Executors.newSingleThreadExecutor()
        lateinit var writing: Future<Throwable?>

        // when
        // 정리가 회원 행을 잠근 뒤, 지우기 전에 저장이 들어온다.
        store.remove(GONE) {
            writing = executor.submit(Callable { catchThrowable { writeTx.executeWithoutResult { activeMembers.require(GONE) } } })
            assertThatThrownBy { writing.get(700, TimeUnit.MILLISECONDS) }.isInstanceOf(TimeoutException::class.java)
        }
        val failure = writing.get(10, TimeUnit.SECONDS)
        executor.shutdown()

        // then
        assertThat(failure).isInstanceOf(MemberInactiveException::class.java)
    }

    @Test
    fun `글을 지우지 못할 때__제거하면__쪽지와 채팅까지 그대로 두고 사진도 지우지 않는다`() {
        // given
        seedPost(POST, GONE, imageUrls = "[\"p1\"]")

        // when
        // then
        ContractPostgres.withRevoked("DELETE", "pawbridge_community.posts") {
            assertNoSideEffects { assertThatThrownBy { store.remove(GONE) {} }.isInstanceOf(DataAccessException::class.java) }
        }
        assertThat(pushed).isEmpty()
        verify(exactly = 0) { media.remove(any()) }
    }

    @Test
    fun `삭제 대기 확인이 실패할 때__제거하면__아무것도 바뀌지 않고 알리지 않는다`() {
        // given
        val before = ContractPostgres.snapshot()

        // when
        // then
        assertThatThrownBy { store.remove(GONE) { throw IllegalStateException("not pending") } }.isInstanceOf(IllegalStateException::class.java)
        assertThat(ContractPostgres.snapshot() == before).isTrue()
        assertThat(pushed).isEmpty()
        verify(exactly = 0) { media.remove(any()) }
    }

    @Test
    fun `알림 처리가 실패할 때__제거하면__커밋은 유지하고 예외를 밖으로 내지 않는다`() {
        // given
        val failing = JdbcContactMemberCleanupStore(write, writeTx, mapper, media) { throw IllegalStateException("push down") }

        // when
        failing.remove(GONE) {}

        // then
        assertThat(count("SELECT count(*) FROM pawbridge_community.private_note_members WHERE member_id = ?", GONE)).isZero()
    }

    private fun ids(table: String, column: String): List<Long> =
        ContractPostgres.admin.queryForList("SELECT $column FROM pawbridge_community.$table ORDER BY $column", Long::class.java)

    private fun seedReport(id: Long, author: Long, imageUrls: String) {
        execute(
            "INSERT INTO pawbridge_community.animal_reports(report_id,author_id,report_kind,description,image_urls,occurred_on," +
                "region,species,created_at,updated_at) VALUES (?,?,'MISSING','정리 제보',?::json,'2026-01-01','강남구','개',now(),now())",
            id, author, imageUrls,
        )
    }

    private fun seedNote(note: UUID, sender: Long, recipient: Long, both: Boolean) {
        execute(
            "INSERT INTO pawbridge_community.private_notes(note_id, sender_id, recipient_id, body, created_at, expires_at) " +
                "VALUES (?, ?, ?, '정리 본문', now(), now() + interval '1 day')",
            note, sender, recipient,
        )
        execute("INSERT INTO pawbridge_community.private_note_mailboxes(member_id, note_id, direction, created_at) VALUES (?, ?, 'SENT', now())", sender, note)
        if (both) {
            execute("INSERT INTO pawbridge_community.private_note_mailboxes(member_id, note_id, direction, created_at) VALUES (?, ?, 'INBOX', now())", recipient, note)
        }
    }

    private fun seedRoom(room: UUID, first: Long, second: Long?) {
        execute(
            "INSERT INTO pawbridge_community.member_chat_rooms(room_id, first_member_id, second_member_id, latest_sequence) VALUES (?, ?, ?, 1)",
            room, minOf(first, second ?: Long.MAX_VALUE), second?.let { maxOf(first, it) },
        )
        execute("INSERT INTO pawbridge_community.member_chat_room_members(room_id, member_id) VALUES (?, ?)", room, first)
        if (second != null) {
            execute("INSERT INTO pawbridge_community.member_chat_room_members(room_id, member_id) VALUES (?, ?)", room, second)
        }
        execute(
            "INSERT INTO pawbridge_community.member_chat_messages(room_id, sequence, sender_id, body, created_at, expires_at) " +
                "VALUES (?, 1, ?, '채팅', now(), now() + interval '1 day')",
            room, first,
        )
        execute(
            "INSERT INTO pawbridge_community.member_chat_requests(sender_id, request_id, request_hash, room_id, sequence, created_at) " +
                "VALUES (?, gen_random_uuid(), repeat('a', 64), ?, 1, now())",
            first, room,
        )
    }

    private companion object {
        const val GONE = 9_924_001L
        const val STAYS = 9_924_002L
        const val POST = 9_924_100L
        const val COMMENT = 9_924_200L
        const val REPORT = 9_924_300L
    }
}
