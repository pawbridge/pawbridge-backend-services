package com.pawbridge.backend.user.internal.statistics.infrastructure

import com.pawbridge.backend.user.internal.infrastructure.jpa.QUser.user
import com.pawbridge.backend.user.internal.statistics.application.SignupStatisticsQuery
import com.pawbridge.backend.user.internal.statistics.application.SignupStatisticsQuery.DailySignupStats
import com.pawbridge.backend.user.internal.statistics.application.SignupStatisticsQuery.SignupPeriods
import com.querydsl.core.types.Projections
import com.querydsl.core.types.dsl.DateExpression
import com.querydsl.core.types.dsl.Expressions
import com.querydsl.jpa.impl.JPAQueryFactory
import jakarta.persistence.EntityManager
import org.springframework.transaction.support.TransactionOperations
import java.time.Clock
import java.time.LocalDate

class JpaSignupStatisticsQuery(
    entities: EntityManager,
    private val readOnlyTransaction: TransactionOperations,
    private val clock: Clock,
) : SignupStatisticsQuery {
    private val queries = JPAQueryFactory(entities)

    override fun daily(startDate: LocalDate, endDate: LocalDate): List<DailySignupStats> =
        readOnlyTransaction.execute { countByDate(startDate, endDate) }!!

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
        fill(startDate, endDate, countByDate(startDate, endDate))

    private fun countByDate(startDate: LocalDate, endDate: LocalDate): List<DailySignupStats> =
        queries.select(Projections.constructor(DailySignupStats::class.java, SIGNUP_DATE, user.userId.count()))
            .from(user)
            .where(SIGNUP_DATE.between(startDate, endDate))
            .groupBy(SIGNUP_DATE)
            .orderBy(SIGNUP_DATE.asc())
            .fetch()

    private companion object {
        private val SIGNUP_DATE: DateExpression<LocalDate> =
            Expressions.dateTemplate(LocalDate::class.java, "cast({0} as LocalDate)", user.createdAt)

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
