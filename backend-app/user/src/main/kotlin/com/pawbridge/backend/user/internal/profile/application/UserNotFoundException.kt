package com.pawbridge.backend.user.internal.profile.application

import com.pawbridge.backend.common.error.BusinessException

class UserNotFoundException : BusinessException(404, "USER_NOT_FOUND", "존재하지 않는 회원입니다.")
