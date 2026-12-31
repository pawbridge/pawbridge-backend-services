package com.pawbridge.backend.user.internal.infrastructure.jpa

import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param
import java.util.Optional

interface UserRepository : Repository<User, Long> {
    @Query("select u.nickname from User u where u.userId = :userId")
    fun findNickname(@Param("userId") userId: Long): Optional<String>

    @Query("select count(u.userId) from User u")
    fun countUsers(): Long
}
