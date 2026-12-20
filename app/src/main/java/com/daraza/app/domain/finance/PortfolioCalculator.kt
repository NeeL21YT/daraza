package com.daraza.app.domain.finance

import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.model.Borrower
import com.daraza.app.domain.model.BorrowerListQuery
import com.daraza.app.domain.model.BorrowerSort
import com.daraza.app.domain.model.BorrowerSummary
import com.daraza.app.domain.model.LoanDetailView
import com.daraza.app.domain.model.LoanFilter
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanSummary
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.PortfolioSummary
import com.daraza.app.domain.model.PortfolioView
import com.daraza.app.domain.model.countsInTotals
import com.daraza.app.domain.model.isOpen
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Turns loan snapshots into the numbers the screens show. It contains NO interest arithmetic: every balance is
 * obtained from [LoanBalanceCalculator]; this object only groups, sums and filters those balances.
 * Pure and clock-free: the valuation date is always passed in.
 */
object PortfolioCalculator {

    fun summarizeLoan(snapshot: LoanSnapshot, borrowerName: String, asOf: LocalDate): LoanSummary {
        // A loan dated after "today" is valued on its own lending date (principal only, nothing accrued).
        val valuationDate = maxOf(asOf, snapshot.loan.lendingDate)
        val sortedConfigs = snapshot.configurations.sortedBy { it.effectiveDate }
        val currentConfig = sortedConfigs.lastOrNull { !it.effectiveDate.isAfter(valuationDate) } ?: sortedConfigs.firstOrNull()
        val latestRepaymentDate = snapshot.repayments
            .asSequence()
            .filter { !it.isReversed && !it.repaymentDate.isAfter(valuationDate) }
            .maxOfOrNull { it.repaymentDate }
        return when (val result = LoanBalanceCalculator.calculate(snapshot, valuationDate)) {
            is DomainResult.Success -> LoanSummary(
                loan = snapshot.loan,
                borrowerName = borrowerName,
                balance = result.value,
                error = null,
                settledOn = if (result.value.status == LoanStatus.SETTLED) settlementDate(snapshot, valuationDate) else null,
                currentConfiguration = currentConfig,
                latestRepaymentDate = latestRepaymentDate,
            )
            is DomainResult.Failure -> LoanSummary(
                loan = snapshot.loan,
                borrowerName = borrowerName,
                balance = null,
                error = result.error,
                settledOn = null,
                currentConfiguration = currentConfig,
                latestRepaymentDate = latestRepaymentDate,
            )
        }
    }

    /** The loan is settled by its last active entry, so that entry's date is the settlement date. */
    private fun settlementDate(snapshot: LoanSnapshot, asOf: LocalDate): LocalDate? =
        snapshot.events().lastOrNull { !it.date.isAfter(asOf) }?.date

    fun compute(borrowers: List<Borrower>, snapshots: List<LoanSnapshot>, asOf: LocalDate): PortfolioView {
        val names = borrowers.associate { it.id to it.name }
        val loans = snapshots.map { summarizeLoan(it, names[it.loan.borrowerId].orEmpty(), asOf) }
        val byBorrower = loans.groupBy { it.loan.borrowerId }
        val summaries = borrowers.map { b -> BorrowerSummary(b, byBorrower[b.id].orEmpty().sortedByDescending { it.loan.lendingDate }) }
        return PortfolioView(asOf, summaries, loans, summarize(loans))
    }

    fun summarize(loans: List<LoanSummary>): PortfolioSummary {
        val zero = Money.zero(Money.DEFAULT_CURRENCY)
        val counted = loans.filter { it.status.countsInTotals }
        val open = counted.filter { it.isOpen }
        return PortfolioSummary(
            totalOutstanding = open.fold(zero) { a, l -> a + l.outstanding },
            principalOutstanding = open.fold(zero) { a, l -> a + (l.balance?.outstandingPrincipal ?: zero) },
            interestOwed = open.fold(zero) { a, l -> a + (l.balance?.totalInterest ?: zero) },
            openLoans = open.size,
            overdueLoans = open.count { it.status == LoanStatus.OVERDUE },
            settledLoans = counted.count { it.status == LoanStatus.SETTLED },
            totalRepaymentsReceived = counted.fold(zero) { a, l -> a + (l.balance?.totalRepayments ?: zero) },
            totalLent = counted.fold(zero) { a, l -> a + l.loan.principal },
            hasAnyLoans = counted.isNotEmpty(),
            interestCollected = counted.fold(zero) { a, l -> a + (l.balance?.interestPaid ?: zero) },
            totalAccruedInterest = counted.fold(zero) { a, l ->
                a + (l.balance?.totalInterest ?: zero) + (l.balance?.interestPaid ?: zero)
            },
        )
    }

    fun loanDetail(snapshot: LoanSnapshot, borrower: Borrower, asOf: LocalDate): LoanDetailView {
        val summary = summarizeLoan(snapshot, borrower.name, asOf)
        val valuationDate = maxOf(asOf, snapshot.loan.lendingDate)
        val configs = snapshot.configurations.sortedBy { it.effectiveDate }
        val current = configs.lastOrNull { !it.effectiveDate.isAfter(valuationDate) } ?: configs.first()
        return LoanDetailView(
            asOf = valuationDate,
            loan = snapshot.loan,
            borrower = borrower,
            configurations = configs,
            currentConfiguration = current,
            balance = summary.balance,
            error = summary.error,
            settledOn = summary.settledOn,
            daysElapsed = ChronoUnit.DAYS.between(snapshot.loan.lendingDate, valuationDate),
            hasFinancialHistory = snapshot.repayments.isNotEmpty() || snapshot.adjustments.isNotEmpty(),
            latestEntryDate = snapshot.events().lastOrNull()?.date,
        )
    }

    // ------------------------------------------------------------------ borrower list: search, filter, sort

    fun matchesFilter(loan: LoanSummary, filter: LoanFilter): Boolean = when (filter) {
        LoanFilter.ALL -> true
        LoanFilter.ACTIVE -> loan.isOpen
        LoanFilter.OVERDUE -> loan.status == LoanStatus.OVERDUE
        LoanFilter.SETTLED -> loan.status == LoanStatus.SETTLED
        LoanFilter.OPEN_ENDED -> loan.loan.loanType == LoanType.OPEN_ENDED && loan.status.countsInTotals
        LoanFilter.FIXED_TERM -> loan.loan.loanType == LoanType.FIXED_TERM && loan.status.countsInTotals
    }

    /** Matches the name (case-insensitive substring) or the phone number (digits only, so "98765" finds "+91 98765 43210"). */
    fun matchesSearch(borrower: Borrower, search: String): Boolean {
        val q = search.trim()
        if (q.isEmpty()) return true
        if (borrower.name.contains(q, ignoreCase = true)) return true
        val digits = q.filter { it.isDigit() }
        val phoneDigits = borrower.phoneNumber.orEmpty().filter { it.isDigit() }
        return digits.isNotEmpty() && phoneDigits.contains(digits)
    }

    /**
     * Borrowers matching the query. A loan filter keeps a borrower when ANY of their loans matches
     * (so a borrower with one overdue and one settled loan appears under both "Overdue" and "Settled").
     */
    fun filterBorrowers(all: List<BorrowerSummary>, query: BorrowerListQuery): List<BorrowerSummary> {
        val matching = all.filter { s ->
            s.borrower.isArchived == query.showArchived &&
                matchesSearch(s.borrower, query.search) &&
                (query.loanFilter == LoanFilter.ALL || s.loans.any { matchesFilter(it, query.loanFilter) })
        }
        return when (query.sort) {
            BorrowerSort.NAME -> matching.sortedWith(compareBy<BorrowerSummary, String>(String.CASE_INSENSITIVE_ORDER) { it.borrower.name }.thenBy { it.borrower.createdAt }.thenBy { it.borrower.id })
            BorrowerSort.OUTSTANDING -> matching.sortedWith(
                compareByDescending<BorrowerSummary> { it.totalOutstanding.amountInPaise }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.borrower.name }
                    .thenBy { it.borrower.id },
            )
        }
    }
}
