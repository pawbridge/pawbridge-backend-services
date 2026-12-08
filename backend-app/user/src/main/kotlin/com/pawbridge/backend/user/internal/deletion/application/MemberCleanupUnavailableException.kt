package com.pawbridge.backend.user.internal.deletion.application

import com.pawbridge.backend.common.error.BusinessException

class MemberCleanupUnavailableException :
    BusinessException(503, "MEMBER_CLEANUP_UNAVAILABLE", "쪽지 정리가 완료되지 않았습니다. 회원 삭제를 다시 시도해 주세요.")
