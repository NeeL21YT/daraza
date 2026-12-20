package com.daraza.app.domain.model

import java.math.BigDecimal
import java.time.LocalDate

enum class ReminderKind {
    OVERDUE,
    DUE_TODAY,
    COLLECT_INTEREST_TODAY,
    DUE_SOON,
    UPCOMING_COLLECT_DAY,
}

val ReminderKind.isActionNeededToday: Boolean
    get() = this == ReminderKind.OVERDUE ||
        this == ReminderKind.DUE_TODAY ||
        this == ReminderKind.COLLECT_INTEREST_TODAY

data class CollectionReminder(
    val loanId: String,
    val borrowerId: String,
    val borrowerName: String,
    val borrowerPhone: String?,
    val kind: ReminderKind,
    val triggerDate: LocalDate,
    val daysDelta: Int,
    val outstanding: Money,
    val accruedInterest: Money,
    val loanPrincipal: Money,
    val ratePercent: BigDecimal?,
    val ratePeriod: InterestRatePeriod?,
    val customPeriodDays: Int?,
    val lendingDate: LocalDate,
    val maturityDate: LocalDate?,
)

data class ReminderFeed(
    val asOf: LocalDate,
    val items: List<CollectionReminder>,
    val overdueCount: Int,
    val dueTodayCount: Int,
    val collectTodayCount: Int,
    val upcomingCount: Int,
) {
    val urgentCount: Int get() = overdueCount + dueTodayCount + collectTodayCount

    companion object {
        val Empty = ReminderFeed(
            asOf = LocalDate.MIN,
            items = emptyList(),
            overdueCount = 0,
            dueTodayCount = 0,
            collectTodayCount = 0,
            upcomingCount = 0,
        )
    }
}

enum class CalendarEventKind {
    OVERDUE_DUE_DATE,
    COLLECT_DAY,
    MATURITY_DUE,
    REPAYMENT_RECORDED,
    LOAN_DISBURSED,
}

data class CalendarEvent(
    val id: String,
    val date: LocalDate,
    val kind: CalendarEventKind,
    val loanId: String,
    val borrowerId: String,
    val borrowerName: String,
    val amount: Money,
    val secondaryAmount: Money? = null,
    val ratePercent: BigDecimal? = null,
    val ratePeriod: InterestRatePeriod? = null,
)

