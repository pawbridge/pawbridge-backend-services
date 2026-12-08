package com.pawbridge.backend.common.error

/**
 * 업무 규칙 때문에 요청을 처리하지 못했음을 알리는 예외의 공통 부모.
 *
 * 각 모듈은 이 예외를 상속해 HTTP 상태, 오류 코드, 사용자에게 보여 줄 한국어 문구를 정한다.
 * boot의 공통 어드바이스가 이 값으로 [ErrorResponse]를 만든다. 웹 기술을 모르는 계층에서도 던질 수 있도록
 * 상태는 Spring 타입 대신 숫자로 둔다.
 */
abstract class BusinessException(
    val status: Int,
    val errorCode: String,
    override val message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause) {
    init {
        require(status in 400..599) { "오류 상태 코드는 400 이상 599 이하여야 합니다: $status" }
        require(errorCode.isNotBlank()) { "오류 코드가 비었습니다." }
    }
}
