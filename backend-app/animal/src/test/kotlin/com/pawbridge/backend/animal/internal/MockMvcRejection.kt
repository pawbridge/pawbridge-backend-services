package com.pawbridge.backend.animal.internal

import jakarta.servlet.ServletException
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.RequestBuilder

/**
 * 요청이 어떤 예외로 거절됐는지 돌려준다.
 *
 * 오류 응답 본문은 boot 공통 어드바이스가 만들고, animal 모듈 시험에는 그 어드바이스가 없다. 그래서
 * 컨트롤러 시험은 본문 대신 "어떤 예외로 멈췄는가"를 본다. Spring 표준 예외는 기본 처리기가 받아
 * `resolvedException`에 남고, 업무 예외는 받는 처리기가 없어 서블릿 예외로 감싸여 나온다.
 */
fun MockMvc.rejection(request: RequestBuilder): Throwable {
    try {
        val result = perform(request).andReturn()
        return result.resolvedException
            ?: throw AssertionError("요청이 거절되지 않았습니다: ${result.response.status}")
    } catch (failure: ServletException) {
        return failure.cause ?: failure
    }
}
