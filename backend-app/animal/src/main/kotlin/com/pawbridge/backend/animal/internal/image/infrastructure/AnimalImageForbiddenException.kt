package com.pawbridge.backend.animal.internal.image.infrastructure

import com.pawbridge.backend.common.error.BusinessException

/** Same message as the former Gateway non-USER path rejection. */
class AnimalImageForbiddenException : BusinessException(403, "ANIMAL_IMAGE_FORBIDDEN", "권한이 부족합니다.")
