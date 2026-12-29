package com.pawbridge.backend.community.internal.post.application

import com.pawbridge.backend.common.error.BusinessException

class TooManyPostPhotosException :
    BusinessException(400, "TOO_MANY_FILES", "사진은 최대 10장까지 올릴 수 있습니다.")
