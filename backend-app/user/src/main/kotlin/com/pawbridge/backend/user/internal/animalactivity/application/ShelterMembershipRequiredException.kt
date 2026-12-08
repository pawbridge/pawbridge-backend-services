package com.pawbridge.backend.user.internal.animalactivity.application

import com.pawbridge.backend.common.error.BusinessException

/** The caller is not an approved shelter member, so it has no shelter whose registered animals could be listed. */
class ShelterMembershipRequiredException :
    BusinessException(403, "SHELTER_MEMBERSHIP_REQUIRED", "보호소 회원만 등록한 동물을 조회할 수 있습니다.")
