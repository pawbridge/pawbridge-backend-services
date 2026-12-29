package com.pawbridge.backend.community.internal.post.application

import com.pawbridge.backend.common.error.BusinessException

class PostPhotoTooLargeException :
    BusinessException(413, "FILE_TOO_LARGE", "사진은 한 장에 10MB까지 올릴 수 있습니다.")
