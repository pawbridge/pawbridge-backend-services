package com.pawbridge.backend.animal.internal.sheltercommand.application

import com.pawbridge.backend.common.error.BusinessException

class ShelterCommandConflictException : BusinessException(409, "SHELTER_IN_USE", "연결된 동물 또는 회원이 있어 보호소를 삭제할 수 없습니다.")
