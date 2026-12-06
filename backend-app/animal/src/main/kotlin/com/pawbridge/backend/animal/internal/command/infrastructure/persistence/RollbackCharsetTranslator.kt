package com.pawbridge.backend.animal.internal.command.infrastructure.persistence

import com.pawbridge.backend.common.error.BusinessException
import com.pawbridge.backend.common.error.BusinessExceptionTranslator

/**
 * DB가 animal 문자셋 제약으로 저장을 거절한 오류를 400 업무 오류로 바꾼다.
 *
 * 이 오류는 저장 중에도, 트랜잭션을 마칠 때도 나서 여러 예외에 감싸여 온다. 그래서 어드바이스가 아니라
 * 공통 어드바이스가 500으로 답하기 직전에 원인 사슬 전체를 본다.
 */
class RollbackCharsetTranslator : BusinessExceptionTranslator {
    override fun translate(failure: Throwable): BusinessException? {
        if (!PostgresqlRollbackCharsetViolation.matches(failure)) {
            return null
        }
        return RollbackCharsetViolationException(failure)
    }
}
