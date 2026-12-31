package com.pawbridge.backend.community.internal.application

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
    // 빈 이름은 응답에서 null이다. 화면이 회원 번호로 대신 보여 준다.
    return distinctIds.associateWith { authorId -> (nicknames[authorId] ?: WITHDRAWN_MEMBER).ifEmpty { null } }
}

internal fun UserNicknameQuery.authorName(authorId: Long): String? = authorNames(listOf(authorId))[authorId]
