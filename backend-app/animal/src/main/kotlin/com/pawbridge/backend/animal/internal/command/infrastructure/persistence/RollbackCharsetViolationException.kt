package com.pawbridge.backend.animal.internal.command.infrastructure.persistence

import com.pawbridge.backend.common.error.BusinessException

/** 되돌림용 문자셋 제약에 걸리는 글자(일부 이모지 등)가 들어온 요청. */
class RollbackCharsetViolationException(cause: Throwable? = null) :
    BusinessException(400, "UNSUPPORTED_CHARACTERS", PostgresqlRollbackCharsetViolation.MESSAGE, cause)
