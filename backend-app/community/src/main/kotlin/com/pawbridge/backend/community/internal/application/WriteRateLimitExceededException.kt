package com.pawbridge.backend.community.internal.application

import com.pawbridge.backend.common.error.BusinessException

class WriteRateLimitExceededException(kind: WriteKind) : BusinessException(429, kind.errorCode, kind.rejection)
