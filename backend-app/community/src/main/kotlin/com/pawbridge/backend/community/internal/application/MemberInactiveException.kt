package com.pawbridge.backend.community.internal.application

import com.pawbridge.backend.common.error.BusinessException

/** 탈퇴했거나 탈퇴를 처리하는 중인 회원이 남은 로그인 토큰으로 글을 쓰려 할 때. */
class MemberInactiveException : BusinessException(403, "MEMBER_INACTIVE", "이용할 수 없는 회원입니다.")
