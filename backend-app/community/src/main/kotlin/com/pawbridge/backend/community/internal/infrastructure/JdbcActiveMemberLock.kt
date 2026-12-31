package com.pawbridge.backend.community.internal.infrastructure

import com.pawbridge.backend.community.internal.application.ActiveMemberLock
import com.pawbridge.backend.community.internal.application.MemberInactiveException
import com.pawbridge.backend.user.api.ContactMemberQuery
import org.springframework.jdbc.core.JdbcOperations

/**
 * 쪽지와 채팅의 저장, 탈퇴 정리(`JdbcContactMemberCleanupStore`)가 함께 잠그는 회원 행을 쓴다.
 *
 * [members]는 JDBC라서 부르는 쪽의 쓰기 트랜잭션에 합류한다. JPA로 옮길 때는 부르는 쪽과 함께 옮긴다.
 */
class JdbcActiveMemberLock(
    private val jdbc: JdbcOperations,
    private val members: ContactMemberQuery,
) : ActiveMemberLock {

    override fun require(memberId: Long) {
        jdbc.update(INSERT_MEMBER, memberId)
        // 기다리는 동안 탈퇴 정리가 이 행을 지웠으면 결과가 없다. 그때는 아래에서 탈퇴한 회원으로 읽힌다.
        jdbc.queryForList(LOCK_MEMBER, Long::class.javaObjectType, memberId)
        // 잠근 뒤에 읽어야 기다리는 동안 커밋된 탈퇴가 보인다.
        if (!members.get(memberId).active) {
            throw MemberInactiveException()
        }
    }

    private companion object {
        private const val INSERT_MEMBER =
            "INSERT INTO pawbridge_community.private_note_members(member_id) VALUES (?) ON CONFLICT DO NOTHING"
        private const val LOCK_MEMBER =
            "SELECT member_id FROM pawbridge_community.private_note_members WHERE member_id = ? FOR UPDATE"
    }
}
