package com.pawbridge.backend

/** 공통 오류 응답 `{code, errorCode, message, data}`의 기대 본문을 만든다. */
internal fun errorBody(
    status: Int,
    errorCode: String,
    message: String,
): String = "{\"code\":$status,\"errorCode\":\"$errorCode\",\"message\":\"$message\",\"data\":null}"

/** 공통 어드바이스가 예상하지 못한 오류에 돌려주는 본문. */
internal val UNEXPECTED_ERROR_BODY: String = errorBody(500, "INTERNAL_SERVER_ERROR", "서버 내부 오류가 발생했습니다.")
