package com.pawbridge.backend.community.internal.post.application

import com.pawbridge.backend.common.error.BusinessException

class PostNotFoundException : BusinessException(404, "POST_NOT_FOUND", "게시글을 찾을 수 없습니다.")
