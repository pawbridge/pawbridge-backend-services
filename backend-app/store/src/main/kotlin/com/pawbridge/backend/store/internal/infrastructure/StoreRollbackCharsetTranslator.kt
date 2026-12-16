package com.pawbridge.backend.store.internal.infrastructure

import com.pawbridge.backend.common.error.BusinessException
import com.pawbridge.backend.common.error.BusinessExceptionTranslator
import com.pawbridge.backend.store.internal.directorder.infrastructure.PostgresqlRollbackCharsetViolation

/**
 * DB가 상점 문자셋 제약으로 저장을 거절한 오류를 400 업무 오류로 바꾼다.
 *
 * 주문 배송 정보나 상품 이름처럼 저장 뒤 트랜잭션을 마칠 때 나는 위반은 여러 예외에 감싸여 오고, 서비스가 미리
 * 알아볼 수 없다. 그래서 공통 어드바이스가 500으로 답하기 직전에 원인 사슬 전체를 본다.
 */
class StoreRollbackCharsetTranslator : BusinessExceptionTranslator {
    override fun translate(failure: Throwable): BusinessException? {
        if (!PostgresqlRollbackCharsetViolation.matches(failure)) {
            return null
        }
        return StoreRollbackCharsetViolationException(failure)
    }
}

/** 되돌림용 문자셋 제약에 걸리는 글자(일부 이모지 등)가 상점 정보에 들어온 요청. */
class StoreRollbackCharsetViolationException(cause: Throwable) :
    BusinessException(400, "UNSUPPORTED_CHARACTERS", PostgresqlRollbackCharsetViolation.MESSAGE, cause)
