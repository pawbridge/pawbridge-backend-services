package com.pawbridge.backend.community.internal.application

/** 회원이 쓰는 글과 댓글의 최대 길이. 이모지도 한 글자로 센다. */
object TextLimits {
    // posts.title 열이 받는 길이와 같다.
    private const val MAX_TITLE = 200
    private const val MAX_POST_CONTENT = 10_000
    private const val MAX_COMMENT = 1_000

    /** 글 수정에서 바꾸지 않는 값은 null이며 검사하지 않는다. */
    fun requirePost(title: String?, content: String?) {
        requireWithin(MAX_TITLE, title, "제목은 200자까지 쓸 수 있습니다.")
        requireWithin(MAX_POST_CONTENT, content, "본문은 10,000자까지 쓸 수 있습니다.")
    }

    fun requireComment(content: String?) {
        requireWithin(MAX_COMMENT, content, "댓글은 1,000자까지 쓸 수 있습니다.")
    }

    private fun requireWithin(maxCharacters: Int, text: String?, rejection: String) {
        if (text != null && text.codePointCount(0, text.length) > maxCharacters) {
            throw CommunityInvalidRequestException(rejection)
        }
    }
}
