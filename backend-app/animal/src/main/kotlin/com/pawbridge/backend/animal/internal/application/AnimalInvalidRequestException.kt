package com.pawbridge.backend.animal.internal.application

import com.pawbridge.backend.common.error.BusinessException

/**
 * 요청 값이 animal 업무 규칙에 맞지 않을 때 쓰는 400 오류. 문구는 화면에 그대로 보이므로 한국어로 쓴다.
 *
 * 예전에는 `IllegalArgumentException`을 어드바이스가 400으로 바꿨다. 그러면 라이브러리나 설정 검사가 던진
 * 영어 문구도 400으로 나가서, 사용자에게 보일 오류만 이 예외로 구분한다.
 */
class AnimalInvalidRequestException(message: String) : BusinessException(400, "INVALID_REQUEST", message)
