package com.pawbridge.backend.animal.internal.image.infrastructure

import com.pawbridge.backend.common.error.BusinessException

/** Same message as the original multipart size rejection. */
class AnimalImageTooLargeException : BusinessException(413, "ANIMAL_IMAGE_TOO_LARGE", "사진 크기 제한을 초과했습니다")
