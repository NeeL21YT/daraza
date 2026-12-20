package com.daraza.app.domain.finance

import com.daraza.app.domain.model.CalendarEvent
import com.daraza.app.domain.model.CalendarEventKind
import com.daraza.app.domain.model.CollectionReminder
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.Loan
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanSummary
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.NotificationPreferences
import com.daraza.app.domain.model.PortfolioView
import com.daraza.app.domain.model.ReminderFeed
import com.daraza.app.domain.model.ReminderKind
import com.daraza.app.domain.model.TransactionType
import com.daraza.app.domain.model.isOpen
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit

/**
 * Pure schedule calculator turning live [PortfolioView] valuations into prioritized
 * "Collect day", maturity and overdue reminders. Clock-free: [asOf] is supplied by the caller.
 */
object CollectionScheduleCalculator {

    /**
     * Next periodic interest collect date on or after [searchFrom] (at least 1 period after [lendingDate]).
     * Returns `null` for `DAILY` loans to avoid noisy everyday alerts.
     */
    fun nextCollectDate(
        lendingDate: LocalDate,
        period: InterestRatePeriod,
        customPeriodDays: Int?,
        searchFrom: LocalDate,
    ): LocalDate? {
        val anchor = maxOf(searchFrom, lendingDate.plusDays(1))
        return when (period) {
            InterestRatePeriod.DAILY -> null
            InterestRatePeriod.WEEKLY -> stepByDays(lendingDate, anchor, 7L)
            InterestRatePeriod.CUSTOM -> customPeriodDays?.takeIf { it > 1 }?.let { stepByDays(lendingDate, anchor, it.toLong()) }
            InterestRatePeriod.MONTHLY -> stepByMonths(lendingDate, anchor, 1L)
            InterestRatePeriod.QUARTERLY -> stepByMonths(lendingDate, anchor, 3L)
            InterestRatePeriod.HALF_YEARLY -> stepByMonths(lendingDate, anchor, 6L)
            InterestRatePeriod.YEARLY -> stepByYears(lendingDate, anchor)
        }
    }

    /** Computes the next collect date for an open loan, skipping any collect day already paid on [asOf]. */
    fun nextCollectDateForLoan(
        loan: Loan,
        config: InterestConfiguration,
        status: LoanStatus,
        latestRepaymentDate: LocalDate?,
        asOf: LocalDate,
    ): LocalDate? {
        if (!status.isOpen) return null
        val from = latestRepaymentDate?.let { maxOf(asOf, it.plusDays(1)) } ?: asOf
        return nextCollectDate(loan.lendingDate, config.ratePeriod, config.customPeriodDays, from)
    }

    fun compute(
        view: PortfolioView,
        prefs: NotificationPreferences = NotificationPreferences(),
        asOf: LocalDate = view.asOf,
    ): ReminderFeed {
        val archivedBorrowerIds = view.borrowers.filter { it.borrower.isArchived }.mapTo(HashSet()) { it.borrower.id }
        val phoneByBorrowerId = view.borrowers.associate { it.borrower.id to it.borrower.phoneNumber }
        val leadDays = prefs.dueSoonDays.coerceAtLeast(0)
        val items = mutableListOf<CollectionReminder>()

        for (summary in view.loans) {
            if (!summary.isOpen) continue
            if (summary.loan.borrowerId in archivedBorrowerIds) continue
            val balance = summary.balance ?: continue
            if (!balance.totalOutstanding.isPositive) continue

            val cfg = summary.currentConfiguration
            val phone = phoneByBorrowerId[summary.loan.borrowerId]
            val reminder = evaluateLoan(summary, cfg, phone, prefs, leadDays, asOf)
            if (reminder != null) items += reminder
        }

        val sorted = items.sortedWith(
            Comparator { a, b ->
                val kindCmp = a.kind.ordinal.compareTo(b.kind.ordinal)
                if (kindCmp != 0) return@Comparator kindCmp
                val deltaCmp = if (a.kind == ReminderKind.OVERDUE) {
                    b.daysDelta.compareTo(a.daysDelta)
                } else {
                    a.daysDelta.compareTo(b.daysDelta)
                }
                if (deltaCmp != 0) return@Comparator deltaCmp
                b.outstanding.amountInPaise.compareTo(a.outstanding.amountInPaise)
            },
        )

        return ReminderFeed(
            asOf = asOf,
            items = sorted,
            overdueCount = sorted.count { it.kind == ReminderKind.OVERDUE },
            dueTodayCount = sorted.count { it.kind == ReminderKind.DUE_TODAY },
            collectTodayCount = sorted.count { it.kind == ReminderKind.COLLECT_INTEREST_TODAY },
            upcomingCount = sorted.count { it.kind == ReminderKind.DUE_SOON || it.kind == ReminderKind.UPCOMING_COLLECT_DAY },
        )
    }

    /**
     * Generates all calendar events for [month] from live loans and ledger activity:
     * overdue due dates, fixed-term maturities, periodic collect days, repayments and disbursements.
     */
    fun eventsForMonth(
        view: PortfolioView,
        month: YearMonth,
        asOf: LocalDate = view.asOf,
    ): Map<LocalDate, List<CalendarEvent>> {
        val monthStart = month.atDay(1)
        val monthEnd = month.atEndOfMonth()
        val archivedIds = view.borrowers.filter { it.borrower.isArchived }.mapTo(HashSet()) { it.borrower.id }
        val result = linkedMapOf<LocalDate, MutableList<CalendarEvent>>()

        fun addEvent(event: CalendarEvent) {
            result.getOrPut(event.date) { mutableListOf() }.add(event)
        }

        val repaymentDatesByLoan = mutableMapOf<String, MutableSet<LocalDate>>()
        for (item in view.transactions) {
            val tx = item.transaction
            if (tx.type == TransactionType.REPAYMENT_RECEIVED) {
                repaymentDatesByLoan.getOrPut(tx.loanId) { HashSet() }.add(tx.effectiveDate)
            }
            if (tx.effectiveDate.isBefore(monthStart) || tx.effectiveDate.isAfter(monthEnd)) continue
            when (tx.type) {
                TransactionType.REPAYMENT_RECEIVED -> addEvent(
                    CalendarEvent(
                        id = "tx_${tx.id}",
                        date = tx.effectiveDate,
                        kind = CalendarEventKind.REPAYMENT_RECORDED,
                        loanId = tx.loanId,
                        borrowerId = "",
                        borrowerName = item.borrowerName,
                        amount = tx.amount,
                    ),
                )
                TransactionType.LOAN_CREATED -> addEvent(
                    CalendarEvent(
                        id = "tx_${tx.id}",
                        date = tx.effectiveDate,
                        kind = CalendarEventKind.LOAN_DISBURSED,
                        loanId = tx.loanId,
                        borrowerId = "",
                        borrowerName = item.borrowerName,
                        amount = tx.amount,
                    ),
                )
                else -> Unit
            }
        }

        for (summary in view.loans) {
            if (!summary.isOpen || summary.loan.borrowerId in archivedIds) continue
            val balance = summary.balance ?: continue
            if (!balance.totalOutstanding.isPositive) continue
            val loan = summary.loan
            val cfg = summary.currentConfiguration
            val paidDates = repaymentDatesByLoan[loan.id].orEmpty()

            val maturity = loan.maturityDate
            if (loan.loanType == LoanType.FIXED_TERM && maturity != null &&
                !maturity.isBefore(monthStart) && !maturity.isAfter(monthEnd)
            ) {
                val kind = if (maturity.isBefore(asOf)) CalendarEventKind.OVERDUE_DUE_DATE else CalendarEventKind.MATURITY_DUE
                addEvent(
                    CalendarEvent(
                        id = "due_${loan.id}_$maturity",
                        date = maturity,
                        kind = kind,
                        loanId = loan.id,
                        borrowerId = loan.borrowerId,
                        borrowerName = summary.borrowerName,
                        amount = balance.totalOutstanding,
                        secondaryAmount = balance.totalInterest,
                        ratePercent = cfg?.rate,
                        ratePeriod = cfg?.ratePeriod,
                    ),
                )
            }

            if (cfg != null && cfg.ratePeriod != InterestRatePeriod.DAILY && summary.status != LoanStatus.OVERDUE) {
                var cursor = maxOf(monthStart, maxOf(asOf, loan.lendingDate.plusDays(1)))
                val capEnd = if (maturity != null && maturity.isBefore(monthEnd)) maturity else monthEnd
                while (!cursor.isAfter(capEnd)) {
                    val collectDate = nextCollectDate(loan.lendingDate, cfg.ratePeriod, cfg.customPeriodDays, cursor) ?: break
                    if (collectDate.isAfter(capEnd)) break
                    val sameAsMaturity = maturity != null && collectDate == maturity
                    if (!sameAsMaturity && collectDate !in paidDates) {
                        addEvent(
                            CalendarEvent(
                                id = "collect_${loan.id}_$collectDate",
                                date = collectDate,
                                kind = CalendarEventKind.COLLECT_DAY,
                                loanId = loan.id,
                                borrowerId = loan.borrowerId,
                                borrowerName = summary.borrowerName,
                                amount = balance.totalOutstanding,
                                secondaryAmount = balance.totalInterest,
                                ratePercent = cfg.rate,
                                ratePeriod = cfg.ratePeriod,
                            ),
                        )
                    }
                    cursor = collectDate.plusDays(1)
                }
            }
        }

        return result.mapValues { (_, list) ->
            list.sortedWith(compareBy<CalendarEvent> { it.kind.ordinal }.thenByDescending { it.amount.amountInPaise })
        }
    }

    private fun evaluateLoan(
        summary: LoanSummary,
        cfg: InterestConfiguration?,
        phone: String?,
        prefs: NotificationPreferences,
        leadDays: Int,
        asOf: LocalDate,
    ): CollectionReminder? {
        val loan = summary.loan
        val balance = summary.balance ?: return null

        fun build(kind: ReminderKind, triggerDate: LocalDate, daysDelta: Int) = CollectionReminder(
            loanId = loan.id,
            borrowerId = loan.borrowerId,
            borrowerName = summary.borrowerName,
            borrowerPhone = phone,
            kind = kind,
            triggerDate = triggerDate,
            daysDelta = daysDelta,
            outstanding = balance.totalOutstanding,
            accruedInterest = balance.totalInterest,
            loanPrincipal = loan.principal,
            ratePercent = cfg?.rate,
            ratePeriod = cfg?.ratePeriod,
            customPeriodDays = cfg?.customPeriodDays,
            lendingDate = loan.lendingDate,
            maturityDate = loan.maturityDate,
        )

        // 1. Overdue loans always take top priority.
        if (summary.status == LoanStatus.OVERDUE) {
            if (!prefs.overdueEnabled) return null
            val due = loan.maturityDate ?: asOf
            val overdueDays = ChronoUnit.DAYS.between(due, asOf).toInt().coerceAtLeast(1)
            return build(ReminderKind.OVERDUE, due, overdueDays)
        }

        if (!prefs.collectDayEnabled) return null

        // 2. Fixed-term maturity today or within advance notice window.
        val maturity = loan.maturityDate
        if (loan.loanType == LoanType.FIXED_TERM && maturity != null) {
            val daysUntilMaturity = ChronoUnit.DAYS.between(asOf, maturity).toInt()
            if (daysUntilMaturity == 0) return build(ReminderKind.DUE_TODAY, maturity, 0)
            if (daysUntilMaturity in 1..leadDays) return build(ReminderKind.DUE_SOON, maturity, daysUntilMaturity)
        }

        // 3. Periodic "Collect day" based on lending anniversary & rate period.
        if (cfg != null) {
            val nextCollect = nextCollectDateForLoan(loan, cfg, summary.status, summary.latestRepaymentDate, asOf)
            if (nextCollect != null) {
                val daysUntilCollect = ChronoUnit.DAYS.between(asOf, nextCollect).toInt()
                if (daysUntilCollect == 0) return build(ReminderKind.COLLECT_INTEREST_TODAY, nextCollect, 0)
                if (daysUntilCollect in 1..leadDays) return build(ReminderKind.UPCOMING_COLLECT_DAY, nextCollect, daysUntilCollect)
            }
        }

        return null
    }

    private fun stepByDays(start: LocalDate, target: LocalDate, periodDays: Long): LocalDate {
        val diff = ChronoUnit.DAYS.between(start, target).coerceAtLeast(periodDays)
        var k = maxOf(1L, diff / periodDays)
        var date = start.plusDays(k * periodDays)
        while (date.isBefore(target)) {
            k++
            date = start.plusDays(k * periodDays)
        }
        return date
    }

    private fun stepByMonths(start: LocalDate, target: LocalDate, periodMonths: Long): LocalDate {
        val diffMonths = ChronoUnit.MONTHS.between(start.withDayOfMonth(1), target.withDayOfMonth(1)).coerceAtLeast(0)
        var k = maxOf(1L, diffMonths / periodMonths)
        var date = start.plusMonths(k * periodMonths)
        while (date.isBefore(target)) {
            k++
            date = start.plusMonths(k * periodMonths)
        }
        return date
    }

    private fun stepByYears(start: LocalDate, target: LocalDate): LocalDate {
        val diffYears = ChronoUnit.YEARS.between(start, target).coerceAtLeast(0)
        var k = maxOf(1L, diffYears)
        var date = start.plusYears(k)
        while (date.isBefore(target)) {
            k++
            date = start.plusYears(k)
        }
        return date
    }
}
