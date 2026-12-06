package com.pawbridge.backend.common.error

/**
 * 오류 응답 본문. 모든 모듈이 같은 모양으로 오류를 돌려준다.
 *
 * - code: HTTP 상태 코드. 본문만 보고도 상태를 알 수 있게 같은 값을 넣는다.
 * - errorCode: 오류 종류를 가리키는 영문 대문자 코드(예: `ANIMAL_NOT_FOUND`, `BAD_REQUEST`).
 * - message: 사용자에게 보여 줄 한국어 문구.
 * - data: 오류에 덧붙일 값. 기존 응답 모양과 맞추려고 두며 지금은 늘 null이다.
 */
data class ErrorResponse(
    val code: Int,
    val errorCode: String,
    val message: String,
    val data: Any? = null,
)
