package com.pawbridge.backend.animal.internal.shelter.application

import com.pawbridge.backend.common.error.BusinessException

class ShelterNotFoundException : BusinessException(404, "SHELTER_NOT_FOUND", "보호소를 찾을 수 없습니다")
