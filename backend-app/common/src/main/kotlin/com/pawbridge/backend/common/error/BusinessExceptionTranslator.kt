package com.pawbridge.backend.common.error

/**
 * 공통 어드바이스가 500으로 답하기 전에 묻는 변환 규칙.
 *
 * 모듈만 알아볼 수 있는 기술 오류(예: 그 모듈 DB 제약 위반)를 업무 오류로 바꿔 알려 줄 때 쓴다.
 * Spring은 오류 하나에 처리 메서드를 하나만 골라, 모듈 어드바이스가 일부만 처리하고 나머지를 공통
 * 어드바이스에 넘길 수 없어서 둔 장치다. 해당하지 않으면 null을 돌려준다.
 */
fun interface BusinessExceptionTranslator {
    fun translate(failure: Throwable): BusinessException?
}
