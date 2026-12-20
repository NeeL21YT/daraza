package com.daraza.app.domain.model

import com.daraza.app.domain.error.DomainError
import java.time.LocalDate

/** "Open" loans are the ones a lender is still waiting on: ACTIVE, MATURED (due today) and OVERDUE. */
val LoanStatus.isOpen: Boolean
    get() = this == LoanStatus.ACTIVE || this == LoanStatus.MATURED || this == LoanStatus.OVERDUE

/** DRAFT and CANCELLED loans are excluded from every total. */
val LoanStatus.countsInTotals: Boolean
    get() = this != LoanStatus.DRAFT && this != LoanStatus.CANCELLED

/**
 * One loan valued on a date. [balance] comes from `LoanBalanceCalculator` (the only source of balances);
 * if that calculation failed, [balance] is null and [error] says why: the UI shows the loan but never invents numbers.
 */
data class LoanSummary(
    val loan: Loan,
    val borrowerName: String,
    val balance: LoanBalance?,
    val error: DomainError?,
    /** The date of the repayment that settled the loan, when it is settled. */
    val settledOn: LocalDate?,
    /** Active configuration in force on the valuation date, used for rate labels & collect-day schedules. */
    val currentConfiguration: InterestConfiguration? = null,
    /** Latest non-reversed repayment on or before the valuation date. */
    val latestRepaymentDate: LocalDate? = null,
) {
    val status: LoanStatus get() = balance?.status ?: loan.status
    val isOpen: Boolean get() = status.isOpen
    val outstanding: Money get() = balance?.totalOutstanding ?: Money.zero(loan.currencyCode)
}

/** A borrower with their loans valued on one date. */
data class BorrowerSummary(
    val borrower: Borrower,
    val loans: List<LoanSummary>,
) {
    private val counted: List<LoanSummary> get() = loans.filter { it.status.countsInTotals }
    private fun zero() = Money.zero(Money.DEFAULT_CURRENCY)

    val openLoanCount: Int get() = loans.count { it.isOpen }
    val settledLoanCount: Int get() = loans.count { it.status == LoanStatus.SETTLED }
    val hasOverdue: Boolean get() = loans.any { it.status == LoanStatus.OVERDUE }
    val totalLent: Money get() = counted.fold(zero()) { acc, l -> acc + l.loan.principal }
    val totalOutstanding: Money get() = loans.filter { it.isOpen }.fold(zero()) { acc, l -> acc + l.outstanding }
    val totalRepaid: Money get() = counted.fold(zero()) { acc, l -> acc + (l.balance?.totalRepayments ?: zero()) }
}

/** Dashboard totals. Open = active + matured + overdue. */
data class PortfolioSummary(
    val totalOutstanding: Money,
    val principalOutstanding: Money,
    /** Interest still owed (accrued + capitalised) on open loans. */
    val interestOwed: Money,
    val openLoans: Int,
    val overdueLoans: Int,
    val settledLoans: Int,
    val totalRepaymentsReceived: Money,
    val totalLent: Money,
    val hasAnyLoans: Boolean,
    /** Interest actually allocated to recorded repayments. */
    val interestCollected: Money = Money.ZERO,
    /** Interest accrued under the engine, including interest already paid. */
    val totalAccruedInterest: Money = Money.ZERO,
) {
    companion object {
        val Empty = PortfolioSummary(Money.ZERO, Money.ZERO, Money.ZERO, 0, 0, 0, Money.ZERO, Money.ZERO, false)
    }
}

data class PortfolioView(
    val asOf: LocalDate,
    val borrowers: List<BorrowerSummary>,
    val loans: List<LoanSummary>,
    val summary: PortfolioSummary,
    /** Complete local ledger projection for reporting and analytics. */
    val transactions: List<ActivityItem> = emptyList(),
)

/** One line of "recent activity": a ledger entry with the borrower it concerns. */
data class ActivityItem(
    val transaction: FinancialTransaction,
    val borrowerName: String,
)

/** Everything the loan-details screen needs, all derived from `LoanBalanceCalculator`. */
data class LoanDetailView(
    val asOf: LocalDate,
    val loan: Loan,
    val borrower: Borrower,
    /** Every configuration the loan has had, oldest first. */
    val configurations: List<InterestConfiguration>,
    /** The configuration in force on [asOf]. */
    val currentConfiguration: InterestConfiguration,
    val balance: LoanBalance?,
    val error: DomainError?,
    val settledOn: LocalDate?,
    val daysElapsed: Long,
    /** True once any repayment or adjustment exists (even reversed): principal/type/maturity are then locked. */
    val hasFinancialHistory: Boolean,
    /** Date of the most recent active repayment/adjustment; new entries and rate changes cannot be dated before it. */
    val latestEntryDate: LocalDate?,
) {
    val status: LoanStatus get() = balance?.status ?: loan.status
    val canRecordRepayment: Boolean get() = status.isOpen
    val canEdit: Boolean get() = status.isOpen || status == LoanStatus.DRAFT
}

enum class LoanFilter { ALL, ACTIVE, OVERDUE, SETTLED, OPEN_ENDED, FIXED_TERM }

enum class BorrowerSort { NAME, OUTSTANDING }

/** Search, filter and sort for the borrower list. [showArchived] picks archived OR active borrowers, never both. */
data class BorrowerListQuery(
    val search: String = "",
    val loanFilter: LoanFilter = LoanFilter.ALL,
    val sort: BorrowerSort = BorrowerSort.NAME,
    val showArchived: Boolean = false,
)
