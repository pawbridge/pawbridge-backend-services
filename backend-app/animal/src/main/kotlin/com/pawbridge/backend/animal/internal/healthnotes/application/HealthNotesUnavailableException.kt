package com.pawbridge.backend.animal.internal.healthnotes.application

import com.pawbridge.backend.common.error.BusinessException

class HealthNotesUnavailableException :
    BusinessException(503, "HEALTH_NOTES_UNAVAILABLE", "건강 표현 풀이를 불러올 수 없습니다. 잠시 후 다시 시도해 주세요")
