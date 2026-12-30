package com.pawbridge.backend.user.internal.infrastructure.jpa

import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table

/** 탈퇴를 처리하는 중인 회원. 행이 있으면 다른 회원에게 탈퇴한 회원으로 보인다. */
@Entity
@Table(schema = "pawbridge_user", name = "contact_deletions")
class ContactDeletion(
    @Id
    val userId: Long,
)
