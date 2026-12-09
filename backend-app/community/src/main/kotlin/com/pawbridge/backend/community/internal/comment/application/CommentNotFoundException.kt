package com.pawbridge.backend.community.internal.comment.application

import com.pawbridge.backend.common.error.BusinessException

class CommentNotFoundException : BusinessException(404, "COMMENT_NOT_FOUND", "댓글을 찾을 수 없습니다.")
