package com.pawbridge.backend.user.internal.infrastructure

import com.pawbridge.backend.common.error.BusinessException
import com.pawbridge.backend.common.error.BusinessExceptionTranslator
import org.postgresql.util.PSQLException
import java.sql.SQLException
import java.util.ArrayDeque
import java.util.Collections
import java.util.IdentityHashMap

/**
 * DB가 회원 문자셋 제약으로 저장을 거절한 오류를 400 업무 오류로 바꾼다.
 *
 * 닉네임 변경처럼 저장 뒤 트랜잭션을 마칠 때 나는 위반은 여러 예외에 감싸여 오고, 서비스가 미리 알아볼 수 없다.
 * 그래서 공통 어드바이스가 500으로 답하기 직전에 원인 사슬 전체를 본다.
 */
class UserRollbackCharsetTranslator : BusinessExceptionTranslator {
    override fun translate(failure: Throwable): BusinessException? {
        if (!matches(failure)) {
            return null
        }
        return UserRollbackCharsetViolationException(failure)
    }

    private fun matches(failure: Throwable): Boolean {
        val visited: MutableSet<Throwable> = Collections.newSetFromMap(IdentityHashMap())
        val pending = ArrayDeque<Throwable>()
        pending.add(failure)
        while (!pending.isEmpty()) {
            val current = pending.removeFirst()
            if (!visited.add(current)) {
                continue
            }
            if (current is PSQLException) {
                val details = current.serverErrorMessage
                val constraint = details?.constraint
                if ("23514" == current.sqlState &&
                    details != null &&
                    "pawbridge_user" == details.schema &&
                    constraint != null &&
                    constraint.startsWith("ck_rollback_charset_")
                ) {
                    return true
                }
            }
            current.cause?.let { pending.addLast(it) }
            // JDBC 배치 오류는 제약 정보를 nextException에 담기도 한다.
            if (current is SQLException) {
                current.nextException?.let { pending.addLast(it) }
            }
        }
        return false
    }
}

/** 되돌림용 문자셋 제약에 걸리는 글자(일부 이모지 등)가 회원 정보에 들어온 요청. */
class UserRollbackCharsetViolationException(cause: Throwable) :
    BusinessException(400, "UNSUPPORTED_CHARACTERS", "일부 이모지 등 지원하지 않는 문자를 제외해 주세요.", cause)
