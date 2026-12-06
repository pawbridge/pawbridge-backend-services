package com.pawbridge.backend.animal.internal.command.infrastructure.service

import com.pawbridge.backend.common.error.BusinessException

class AnimalCommandForbiddenException : BusinessException(403, "ANIMAL_COMMAND_FORBIDDEN", "동물 변경 권한이 없습니다.")
