package com.pawbridge.backend.community.internal.application

/**
 * 회원이 새로 쓴 것을 저장하는 트랜잭션 안에서, 저장하기 직전에 부른다.
 *
 * 탈퇴 정리가 도는 중이면 끝나기를 기다렸다가 [MemberInactiveException]을 던지고, 아니면 이 트랜잭션이 끝날 때까지 정리를
 * 기다리게 한다. 그래서 정리가 지나간 뒤에 글이 저장되지 않는다. 사진을 올리기 전의 확인([activeAuthorName])만으로는
 * 올리는 동안 끝난 탈퇴를 알 수 없다.
 */
fun interface ActiveMemberLock {
    fun require(memberId: Long)
}
