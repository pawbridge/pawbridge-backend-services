package com.pawbridge.backend.user.internal.profile.infrastructure

import com.pawbridge.backend.user.internal.infrastructure.jpa.QUser.user
import com.pawbridge.backend.user.internal.profile.application.UserProfile
import com.querydsl.core.types.ConstructorExpression
import com.querydsl.core.types.Projections

/** 회원 정보로 내보내는 일곱 열. 회원 한 명 조회와 관리자 회원 목록이 함께 쓴다. */
internal val USER_PROFILE: ConstructorExpression<UserProfile> = Projections.constructor(
    UserProfile::class.java,
    user.userId,
    user.email,
    user.name,
    user.nickname,
    user.provider,
    user.role,
    user.createdAt,
)
