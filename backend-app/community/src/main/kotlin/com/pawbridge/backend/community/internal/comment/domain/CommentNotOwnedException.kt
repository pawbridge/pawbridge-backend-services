package com.pawbridge.backend.community.internal.comment.domain

import com.pawbridge.backend.common.error.BusinessException

class CommentNotOwnedException : BusinessException(403, "COMMENT_FORBIDDEN", "댓글에 접근할 권한이 없습니다.")
