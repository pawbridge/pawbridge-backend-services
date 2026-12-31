package com.pawbridge.backend.community.internal.application

import com.pawbridge.backend.user.api.ContactMemberQuery
import com.pawbridge.backend.user.api.UserNicknameQuery

private const val WITHDRAWN_MEMBER = "탈퇴한 회원"

/**
 * 글, 댓글, 실종 제보에 보여 줄 작성자 이름을 한 번의 조회로 찾는다.
 *
 * 이름을 읽지 못하면 예외를 그대로 던진다. 저장하는 기능은 사진을 올리거나 저장하기 전에 부른다.
 */
internal fun UserNicknameQuery.authorNames(authorIds: Collection<Long>): Map<Long, String?> {
    val distinctIds = authorIds.distinct()
    if (distinctIds.isEmpty()) {
        return emptyMap()
    }
    val nicknames = findNicknames(distinctIds)
    // 빈 이름은 응답에서 null이다.
    return distinctIds.associateWith { authorId -> (nicknames[authorId] ?: WITHDRAWN_MEMBER).ifEmpty { null } }
}

internal fun UserNicknameQuery.authorName(authorId: Long): String? = authorNames(listOf(authorId))[authorId]

/**
 * 글, 댓글, 실종 제보를 새로 쓰는 회원의 이름. 탈퇴했거나 탈퇴를 처리하는 중이면 [MemberInactiveException]을 던진다.
 *
 * 회원을 지워도 이미 받은 로그인 토큰은 만료될 때까지 쓸 수 있어, 확인하지 않으면 지운 회원의 글이 다시 생긴다.
 * 저장할 때는 [ActiveMemberLock]으로 한 번 더 확인한다.
 */
internal fun ContactMemberQuery.activeAuthorName(authorId: Long): String? {
    val member = get(authorId)
    if (!member.active) {
        throw MemberInactiveException()
    }
    return member.nickname?.ifEmpty { null }
}
