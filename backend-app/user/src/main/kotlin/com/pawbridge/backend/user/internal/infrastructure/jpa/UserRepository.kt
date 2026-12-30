package com.pawbridge.backend.user.internal.infrastructure.jpa

import com.pawbridge.backend.user.internal.statistics.application.SignupStatisticsQuery.DailySignupStats
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param
import java.time.LocalDate
import java.util.Optional

interface UserRepository : Repository<User, Long> {
    @Query("select u.nickname from User u where u.userId = :userId")
    fun findNickname(@Param("userId") userId: Long): Optional<String>

    @Query("select count(u.userId) from User u")
    fun countUsers(): Long

    /** 가입 날짜별 회원 수. 가입한 회원이 없는 날은 나오지 않는다. */
    @Query(
        "select new com.pawbridge.backend.user.internal.statistics.application.SignupStatisticsQuery\$DailySignupStats(" +
            "cast(u.createdAt as LocalDate), count(u.userId)) " +
            "from User u where cast(u.createdAt as LocalDate) between :start and :end " +
            "group by cast(u.createdAt as LocalDate) order by cast(u.createdAt as LocalDate)",
    )
    fun countDailySignups(@Param("start") start: LocalDate, @Param("end") end: LocalDate): List<DailySignupStats>
}
