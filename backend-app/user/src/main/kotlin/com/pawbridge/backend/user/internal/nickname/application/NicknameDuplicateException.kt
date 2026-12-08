package com.pawbridge.backend.user.internal.nickname.application

import com.pawbridge.backend.common.error.BusinessException

class NicknameDuplicateException : BusinessException(409, "NICKNAME_DUPLICATE", "이미 사용 중인 닉네임입니다.")
