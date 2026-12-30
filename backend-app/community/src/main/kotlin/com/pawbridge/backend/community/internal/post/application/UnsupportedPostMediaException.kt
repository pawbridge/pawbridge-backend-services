package com.pawbridge.backend.community.internal.post.application

import com.pawbridge.backend.common.error.BusinessException

class UnsupportedPostMediaException :
    BusinessException(
        400,
        "UNSUPPORTED_FILE_TYPE",
        "지원하지 않는 파일 형식입니다. JPG, PNG, GIF, WebP 사진을 올려 주세요.",
    )
