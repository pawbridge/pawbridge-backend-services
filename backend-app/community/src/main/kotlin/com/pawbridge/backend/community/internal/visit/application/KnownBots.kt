package com.pawbridge.backend.community.internal.visit.application

/** 스스로 이름을 밝힌 로봇. 사람인 척하는 프로그램은 여기서 가려내지 못한다. */
object KnownBots {
    // Yeti는 네이버 검색 로봇이다. 이름에 bot이 들어 있지 않다.
    private val NAMES = Regex("bot|crawler|spider|slurp|yeti|headlesschrome|facebookexternalhit", RegexOption.IGNORE_CASE)

    fun matches(userAgent: String?): Boolean = userAgent != null && NAMES.containsMatchIn(userAgent)
}
