package com.pawbridge.backend.store.internal.application

import com.pawbridge.backend.common.error.BusinessException

/**
 * 요청 값이 상점 업무 규칙에 맞지 않을 때 쓰는 400 오류.
 *
 * 예전에는 상점 어드바이스가 `IllegalArgumentException`을 모두 이 응답으로 바꿨다. 그러면 라이브러리나 설정 검사가
 * 던진 예외도 400이 되므로, 사용자 입력 때문에 거절하는 곳만 이 예외를 던진다. 화면에는 늘 같은 문구를 보이고,
 * [reason]은 코드를 읽는 사람을 위한 설명이라 응답과 로그에 싣지 않는다.
 */
class StoreInvalidRequestException(
    val reason: String,
    cause: Throwable? = null,
) : BusinessException(400, "INVALID_REQUEST", "입력값이 올바르지 않습니다.", cause)
