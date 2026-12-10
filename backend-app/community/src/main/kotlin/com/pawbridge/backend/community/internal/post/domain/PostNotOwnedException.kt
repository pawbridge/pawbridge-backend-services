package com.pawbridge.backend.community.internal.post.domain

import com.pawbridge.backend.common.error.BusinessException

class PostNotOwnedException : BusinessException(403, "POST_FORBIDDEN", "게시글에 접근할 권한이 없습니다.")
