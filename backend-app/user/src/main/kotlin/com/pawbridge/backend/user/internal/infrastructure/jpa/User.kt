package com.pawbridge.backend.user.internal.infrastructure.jpa

import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.LocalDateTime

/** 회원. 지금은 조회에만 쓰고, 조회에 쓰지 않는 비밀번호와 소셜 계정 번호는 일부러 넣지 않았다. */
@Entity
@Table(schema = "pawbridge_user", name = "users")
class User(
    @Id
    val userId: Long,
    val email: String,
    val name: String,
    val nickname: String,
    val provider: String,
    val role: String,
    val createdAt: LocalDateTime?,
)
