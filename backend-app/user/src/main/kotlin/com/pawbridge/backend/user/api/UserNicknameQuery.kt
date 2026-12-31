package com.pawbridge.backend.user.api

interface UserNicknameQuery {
    /**
     * 회원 번호마다 닉네임을 한 번의 조회로 찾는다. 없는 회원은 결과에 넣지 않는다.
     *
     * 읽지 못하면 예외를 그대로 던진다. 회원이 없는 것과 구분할 수 있게 다른 값으로 바꾸지 않는다.
     */
    fun findNicknames(userIds: Collection<Long>): Map<Long, String>
}
