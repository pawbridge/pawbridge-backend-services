package com.pawbridge.backend.community.internal.post.domain

import com.pawbridge.backend.common.error.BusinessException

class PostBoardNotAllowedException :
    BusinessException(400, "POST_BOARD_NOT_ALLOWED", "실종·목격 제보는 전용 등록 화면에서 작성해 주세요.")
