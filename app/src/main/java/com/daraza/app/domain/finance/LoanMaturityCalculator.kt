package com.daraza.app.domain.finance

import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanType
import java.time.LocalDate

/**
 * Lifecycle status as of any date. Pure function of the facts: a loan is NEVER settled just because a date passed.
 *
 *  - DRAFT and CANCELLED are explicit user decisions and are returned as stored.
 *  - Otherwise, nothing owed → SETTLED.
 *  - FIXED_TERM: before maturity ACTIVE; ON the maturity date MATURED (due today); after it, while anything is unpaid, OVERDUE.
 *  - OPEN_ENDED: ACTIVE until settled.
 */
object LoanMaturityCalculator {

    fun statusAsOf(
        storedStatus: LoanStatus,
        loanType: LoanType,
        maturityDate: LocalDate?,
        asOf: LocalDate,
        totalOutstandingInPaise: Long,
    ): LoanStatus {
        if (storedStatus == LoanStatus.DRAFT || storedStatus == LoanStatus.CANCELLED) return storedStatus
        if (totalOutstandingInPaise == 0L) return LoanStatus.SETTLED
        if (loanType == LoanType.OPEN_ENDED || maturityDate == null) return LoanStatus.ACTIVE
        return when {
            asOf.isBefore(maturityDate) -> LoanStatus.ACTIVE
            asOf == maturityDate -> LoanStatus.MATURED
            else -> LoanStatus.OVERDUE
        }
    }

    /**
     * Maturity date for a term of whole [months]: counted from the lending date and clamped to month end
     * (lent 30 Nov + 3 months = 28/29 Feb; lent 17 Dec 2026 + 4 months = 17 Apr 2027).
     */
    fun maturityAfterMonths(lendingDate: LocalDate, months: Long): LocalDate = lendingDate.plusMonths(months)

    fun maturityAfterDays(lendingDate: LocalDate, days: Long): LocalDate = lendingDate.plusDays(days)
}
