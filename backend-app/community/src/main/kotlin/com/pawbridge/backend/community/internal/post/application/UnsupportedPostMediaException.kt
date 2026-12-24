package com.pawbridge.backend.community.internal.post.application

import com.pawbridge.backend.common.error.BusinessException

/** 영상도 받지만 화면이 첨부를 사진으로만 보여 주므로, 안내에는 사진 형식만 적는다. */
class UnsupportedPostMediaException :
    BusinessException(
        400,
        "UNSUPPORTED_FILE_TYPE",
        "지원하지 않는 파일 형식입니다. JPG, PNG, GIF, WebP 사진을 올려 주세요.",
    )
