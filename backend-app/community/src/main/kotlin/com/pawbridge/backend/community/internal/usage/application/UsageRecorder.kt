package com.pawbridge.backend.community.internal.usage.application

interface UsageRecorder {
    /** 저장하지 못해도 예외를 내지 않는다. 방문자 쿠키가 없거나 맞지 않을 때만 쿠키 초기화를 요구한다. */
    fun record(cookie: String?, client: UsageClient, items: List<UsageItem>)

    /** 보관 기간(365일)이 지난 기록을 지운다. */
    fun cleanup()
}
