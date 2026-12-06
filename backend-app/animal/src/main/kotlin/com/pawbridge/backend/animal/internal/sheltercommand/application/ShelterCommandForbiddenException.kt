package com.pawbridge.backend.animal.internal.sheltercommand.application

import com.pawbridge.backend.common.error.BusinessException

class ShelterCommandForbiddenException : BusinessException(403, "SHELTER_COMMAND_FORBIDDEN", "보호소 정보 변경 권한이 없습니다.")
