package com.pawbridge.backend.store.internal.infrastructure

import com.pawbridge.backend.store.internal.application.StoreInvalidRequestException

/**
 * 요청으로 받은 상태 이름을 열거형 값으로 바꾼다. 없는 이름이면 400 입력 오류를 던진다.
 *
 * `Enum.valueOf`는 없는 이름에 `IllegalArgumentException`을 던지는데, 공통 어드바이스는 그 예외를 500으로 답한다.
 */
internal inline fun <reified T : Enum<T>> requestedEnum(name: String): T {
    return enumValues<T>().firstOrNull { value -> value.name == name }
        ?: throw StoreInvalidRequestException("지원하지 않는 상태 값입니다.")
}
