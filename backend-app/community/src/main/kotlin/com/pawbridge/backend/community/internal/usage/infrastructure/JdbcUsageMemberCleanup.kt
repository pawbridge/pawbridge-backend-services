package com.pawbridge.backend.community.internal.usage.infrastructure

import org.springframework.jdbc.core.JdbcOperations

/**
 * 회원 삭제 때 이용 기록에서 회원 번호만 지운다. 기록은 보관 기간까지 남고 방문자 쿠키 번호로만 묶인다.
 * 수집을 꺼도 모은 기록은 남으므로 설정과 상관없이 지운다. 다시 실행해도 결과가 같다.
 */
class JdbcUsageMemberCleanup(private val jdbc: JdbcOperations) {
    /** 지운 줄 수. 테이블(community V15)을 만들기 전이면 회원 삭제를 막지 않도록 아무것도 하지 않는다. */
    fun forget(memberId: Long): Int {
        if (jdbc.queryForObject(INSTALLED_SQL, Boolean::class.javaObjectType) != true) {
            return 0
        }
        return jdbc.update(FORGET_SQL, memberId)
    }

    private companion object {
        private const val INSTALLED_SQL = "SELECT to_regclass('pawbridge_community.usage_record') IS NOT NULL"
        private const val FORGET_SQL = "UPDATE pawbridge_community.usage_record SET member_id = NULL WHERE member_id = ?"
    }
}
