package com.pawbridge.backend.community.internal.homevideo.application

import com.pawbridge.backend.common.error.BusinessException

/** YouTube에서 영상 정보를 받지 못한 경우. 잠시 뒤 다시 시도하면 될 수 있어 503으로 알린다. */
class HomeVideoSourceUnavailableException :
    BusinessException(503, "VIDEO_SOURCE_UNAVAILABLE", "YouTube 정보를 확인하지 못했습니다. 잠시 후 다시 시도해 주세요.")
