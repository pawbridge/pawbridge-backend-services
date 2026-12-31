package com.pawbridge.backend.community.internal.usage.application

interface UsageRecorder {
    /** 저장하지 못해도 예외를 내지 않는다. 방문자 쿠키가 없거나 맞지 않을 때만 쿠키 초기화를 요구한다. */
    fun record(cookie: String?, client: UsageClient, items: List<UsageItem>)

    /** 이 방문자가 남긴 기록을 모두 지운다. 지우지 못하면 예외를 낸다(지워졌다고 잘못 알리지 않게). */
    fun forget(cookie: String?)

    fun cleanup()
}
