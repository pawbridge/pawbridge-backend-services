package com.pawbridge.backend.user.internal.statistics.infrastructure

import com.pawbridge.backend.user.internal.infrastructure.jpa.UserRepository
import com.pawbridge.backend.user.internal.statistics.application.SignupStatisticsQuery
import com.pawbridge.backend.user.internal.statistics.application.SignupStatisticsQuery.DailySignupStats
import com.pawbridge.backend.user.internal.statistics.application.SignupStatisticsQuery.SignupPeriods
import org.springframework.transaction.support.TransactionOperations
import java.time.Clock
import java.time.LocalDate

class JpaSignupStatisticsQuery(
    private val users: UserRepository,
    private val readOnlyTransaction: TransactionOperations,
    private val clock: Clock,
) : SignupStatisticsQuery {

    override fun daily(startDate: LocalDate, endDate: LocalDate): List<DailySignupStats> =
        readOnlyTransaction.execute { users.countDailySignups(startDate, endDate) }!!

    override fun periods(): SignupPeriods =
        readOnlyTransaction.execute {
            val today = LocalDate.now(clock)
            SignupPeriods(
                filled(today, today),
                filled(today.minusDays(6), today),
                filled(today.minusDays(29), today),
                filled(today.withDayOfMonth(1), today),
            )
        }!!

    private fun filled(startDate: LocalDate, endDate: LocalDate): List<DailySignupStats> =
        fill(startDate, endDate, users.countDailySignups(startDate, endDate))

    private companion object {
        private fun fill(startDate: LocalDate, endDate: LocalDate, rows: List<DailySignupStats>): List<DailySignupStats> {
            val counts = rows.associate { stats -> stats.date to stats.count }
            val result = ArrayList<DailySignupStats>()
            var date = startDate
            while (!date.isAfter(endDate)) {
                result.add(DailySignupStats(date, counts[date] ?: 0L))
                date = date.plusDays(1)
            }
            return result
        }
    }
}
