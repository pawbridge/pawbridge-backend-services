package com.pawbridge.backend.user.internal.infrastructure.jpa

import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param

interface UserRepository : Repository<User, Long> {
    @Query("select u.userId as userId, u.nickname as nickname from User u where u.userId in :userIds")
    fun findNicknames(@Param("userIds") userIds: Collection<Long>): List<UserNickname>

    @Query("select count(u.userId) from User u")
    fun countUsers(): Long
}

interface UserNickname {
    val userId: Long
    val nickname: String
}
