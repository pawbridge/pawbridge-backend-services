package com.pawbridge.backend.community.internal.application

/** 횟수를 따로 세는 작성 종류와 회원 한 명의 한도. */
enum class WriteKind(
    val perMinute: Int,
    val perDay: Int,
    val errorCode: String,
    private val action: String,
) {
    /** 사진을 바꾸는 수정도 저장소에 새 사진을 올리므로 글 작성과 함께 센다. */
    POST(perMinute = 5, perDay = 20, errorCode = "POST_RATE_LIMITED", action = "글 작성과 사진 교체는"),
    COMMENT(perMinute = 10, perDay = 100, errorCode = "COMMENT_RATE_LIMITED", action = "댓글 작성은"),
    REPORT(perMinute = 5, perDay = 20, errorCode = "REPORT_RATE_LIMITED", action = "제보 작성은"),
    ;

    val rejection: String
        get() = "$action 1분에 ${perMinute}번, 하루에 ${perDay}번까지 할 수 있습니다. 잠시 후 다시 시도해 주세요."
}
