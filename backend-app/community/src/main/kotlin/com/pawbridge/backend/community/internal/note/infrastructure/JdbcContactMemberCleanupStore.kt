package com.pawbridge.backend.community.internal.note.infrastructure

import com.fasterxml.jackson.databind.ObjectMapper
import com.pawbridge.backend.community.internal.note.application.ContactMemberCleanupStore
import com.pawbridge.backend.community.internal.post.application.PostMediaRemover
import com.pawbridge.backend.community.internal.post.infrastructure.readPostImageUrls
import java.util.Collections
import java.util.UUID
import java.util.function.LongConsumer
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.JdbcOperations
import org.springframework.jdbc.core.RowMapper
import org.springframework.transaction.support.TransactionOperations
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

class JdbcContactMemberCleanupStore(
    private val jdbc: JdbcOperations,
    private val transaction: TransactionOperations,
    private val objectMapper: ObjectMapper,
    private val media: PostMediaRemover,
    private val committedCleanup: LongConsumer,
) : ContactMemberCleanupStore {

    override fun remove(
        memberId: Long,
        requireDeletionPending: Runnable,
    ) {
        val imageUrls = transaction.execute {
            jdbc.update(INSERT_MEMBER_SQL, memberId)
            jdbc.queryForObject(LOCK_MEMBER_SQL, Long::class.javaObjectType, memberId)
            requireDeletionPending.run()
            withdrawNotes(memberId)
            if (jdbc.queryForObject(CHAT_INSTALLED_SQL, Boolean::class.javaObjectType)!!) {
                withdrawChat(memberId)
            }
            val written = deleteWritten(memberId)
            TransactionSynchronizationManager.registerSynchronization(
                object : TransactionSynchronization {
                    override fun afterCommit() {
                        try {
                            committedCleanup.accept(memberId)
                        } catch (failure: RuntimeException) {
                            log.warn(
                                "Private note push failed ({}); REST restoration remains available",
                                failure.javaClass.simpleName,
                            )
                        }
                    }
                },
            )
            written
        }
        // 되돌릴 수 없는 사진 삭제는 커밋된 뒤에, DB 연결을 돌려준 다음 한다.
        media.remove(imageUrls)
    }

    /** 회원이 쓴 글(다른 회원의 댓글까지), 댓글, 실종 제보를 지우고 거기 있던 사진 주소를 돌려준다. 예전에 숨긴 것도 지운다. */
    private fun deleteWritten(memberId: Long): List<String?> {
        // 글을 먼저 잠가, 저장 중인 댓글이 끝나기를 기다린 뒤 함께 지운다(JdbcPostDeletion과 같은 순서).
        jdbc.query(LOCK_POSTS_SQL, RowMapper { row, _ -> row.getLong("post_id") }, memberId)
        jdbc.update(DELETE_COMMENTS_SQL, memberId, memberId)
        return listOf(DELETE_POSTS_SQL, DELETE_REPORTS_SQL).flatMap { sql ->
            jdbc.query(sql, RowMapper { row, _ -> objectMapper.readPostImageUrls(row.getString("image_urls")).orEmpty() }, memberId)
                .flatten()
        }
    }

    private fun withdrawNotes(memberId: Long) {
        val affectedNotes: List<UUID> = jdbc.query(
            AFFECTED_NOTES_SQL,
            RowMapper { row, _ -> row.getObject("note_id", UUID::class.java) },
            memberId,
            memberId,
        )
        jdbc.update(CLEAR_REQUEST_HASH_SQL, memberId, memberId)
        jdbc.update(CLEAR_CONTEXT_SQL, memberId, memberId)
        jdbc.update(DELETE_MEMBER_SQL, memberId)
        var start = 0
        while (start < affectedNotes.size) {
            val batch = affectedNotes.subList(start, Math.min(start + CLEANUP_BATCH_SIZE, affectedNotes.size))
            val placeholders = Collections.nCopies(batch.size, "?").joinToString(",")
            val sql = DELETE_ORPHAN_NOTES_SQL.format(placeholders)
            jdbc.update(sql, *batch.toTypedArray<Any?>())
            start += CLEANUP_BATCH_SIZE
        }
    }

    private fun withdrawChat(memberId: Long) {
        val rooms: List<UUID> = jdbc.queryForList(CHAT_ROOMS_SQL, UUID::class.java, memberId)
        jdbc.update(DELETE_CHAT_ROOM_MEMBER_SQL, memberId)
        jdbc.update(DELETE_CHAT_REQUESTS_SQL, memberId)
        jdbc.update(CLEAR_CHAT_MESSAGE_SENDER_SQL, memberId)
        jdbc.update(CLEAR_FIRST_MEMBER_SQL, memberId)
        jdbc.update(CLEAR_SECOND_MEMBER_SQL, memberId)
        for (room in rooms) {
            jdbc.update(DELETE_EMPTY_ROOM_SQL, room)
        }
    }

    private companion object {
        private val log = LoggerFactory.getLogger(JdbcContactMemberCleanupStore::class.java)
        private const val CLEANUP_BATCH_SIZE = 300

        private val INSERT_MEMBER_SQL = """
            INSERT INTO pawbridge_community.private_note_members(member_id)
            VALUES (?) ON CONFLICT DO NOTHING
        """.trimIndent() + "\n"

        private val LOCK_MEMBER_SQL = """
            SELECT member_id FROM pawbridge_community.private_note_members
            WHERE member_id = ? FOR UPDATE
        """.trimIndent() + "\n"

        private const val CHAT_INSTALLED_SQL = "SELECT to_regclass('pawbridge_community.member_chat_rooms') IS NOT NULL"

        private val AFFECTED_NOTES_SQL = """
            SELECT note_id FROM pawbridge_community.private_notes
            WHERE sender_id = ? OR recipient_id = ? ORDER BY note_id FOR UPDATE
        """.trimIndent() + "\n"

        private val CLEAR_REQUEST_HASH_SQL = """
            UPDATE pawbridge_community.private_note_requests SET request_hash = NULL
            WHERE note_id IN (
                SELECT note_id FROM pawbridge_community.private_notes WHERE sender_id = ? OR recipient_id = ?
            )
        """.trimIndent() + "\n"

        private val CLEAR_CONTEXT_SQL = """
            UPDATE pawbridge_community.private_notes SET context_type = NULL, context_id = NULL
            WHERE sender_id = ? OR recipient_id = ?
        """.trimIndent() + "\n"

        private const val DELETE_MEMBER_SQL = "DELETE FROM pawbridge_community.private_note_members WHERE member_id = ?"

        private val DELETE_ORPHAN_NOTES_SQL = """
            DELETE FROM pawbridge_community.private_notes n
            WHERE note_id IN (%s) AND NOT EXISTS(
                SELECT 1 FROM pawbridge_community.private_note_mailboxes m WHERE m.note_id = n.note_id
            )
        """.trimIndent() + "\n"

        private const val CHAT_ROOMS_SQL =
            "SELECT room_id FROM pawbridge_community.member_chat_room_members WHERE member_id=?"
        private const val DELETE_CHAT_ROOM_MEMBER_SQL =
            "DELETE FROM pawbridge_community.member_chat_room_members WHERE member_id=?"
        private const val DELETE_CHAT_REQUESTS_SQL =
            "DELETE FROM pawbridge_community.member_chat_requests WHERE sender_id=?"
        private const val CLEAR_CHAT_MESSAGE_SENDER_SQL =
            "UPDATE pawbridge_community.member_chat_messages SET sender_id=NULL WHERE sender_id=?"
        private const val CLEAR_FIRST_MEMBER_SQL =
            "UPDATE pawbridge_community.member_chat_rooms SET first_member_id=NULL WHERE first_member_id=?"
        private const val CLEAR_SECOND_MEMBER_SQL =
            "UPDATE pawbridge_community.member_chat_rooms SET second_member_id=NULL WHERE second_member_id=?"

        private val DELETE_EMPTY_ROOM_SQL = """
            DELETE FROM pawbridge_community.member_chat_rooms r WHERE room_id=? AND NOT EXISTS(
              SELECT 1 FROM pawbridge_community.member_chat_room_members a WHERE a.room_id=r.room_id)
        """.trimIndent() + "\n"

        private const val LOCK_POSTS_SQL =
            "SELECT post_id FROM pawbridge_community.posts WHERE author_id=? ORDER BY post_id FOR UPDATE"
        private val DELETE_COMMENTS_SQL = """
            DELETE FROM pawbridge_community.comments
            WHERE author_id=? OR post_id IN (SELECT post_id FROM pawbridge_community.posts WHERE author_id=?)
        """.trimIndent()
        private const val DELETE_POSTS_SQL = "DELETE FROM pawbridge_community.posts WHERE author_id=? RETURNING image_urls"
        private const val DELETE_REPORTS_SQL =
            "DELETE FROM pawbridge_community.animal_reports WHERE author_id=? RETURNING image_urls"
    }
}
