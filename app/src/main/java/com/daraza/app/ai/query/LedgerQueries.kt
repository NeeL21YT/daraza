package com.daraza.app.ai.query

import com.daraza.app.ai.action.LedgerGateway
import com.daraza.app.ai.intent.TimePeriod
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.model.BorrowerSummary
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanSummary
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.countsInTotals
import com.daraza.app.domain.model.isOpen
import com.daraza.app.util.DateFormatter
import com.daraza.app.util.formatInr
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

/** The read-only questions the assistant can answer. Gemini picks one; Daraza validates it and computes the answer. */
sealed interface LedgerQuery {
    data object TotalLent : LedgerQuery
    data class Outstanding(val borrowerId: String?) : LedgerQuery
    data object TopBorrowers : LedgerQuery
    data object ActiveBorrowerCount : LedgerQuery
    data class BorrowerDetails(val borrowerId: String) : LedgerQuery
    data class LoanDetails(val borrowerId: String) : LedgerQuery
    data object Overdue : LedgerQuery
    data class Interest(val period: TimePeriod) : LedgerQuery
    data class Monthly(val month: YearMonth) : LedgerQuery
    data class RepaymentHistory(val borrowerId: String) : LedgerQuery
    data class ExplainInterest(val loanId: String) : LedgerQuery
}

data class AnswerLine(val label: String, val value: String)

/**
 * A computed answer. [summary] is a complete plain-English sentence made locally; [lines] are the figures. [facts] is the
 * minimal text that may be shared with Gemini for rewording. [allowedPaise] lists every amount that appears, so any amount in
 * Gemini's wording that is NOT one of them is detected and the local [summary] is used instead.
 */
data class QueryAnswer(
    val title: String,
    val summary: String,
    val lines: List<AnswerLine>,
    val facts: String,
    val allowedPaise: Set<Long>,
    val loanId: String? = null,
)

fun rateLabel(rate: BigDecimal, period: InterestRatePeriod, customDays: Int?): String {
    val r = rate.stripTrailingZeros().toPlainString()
    return when (period) {
        InterestRatePeriod.DAILY -> "$r% per day"
        InterestRatePeriod.WEEKLY -> "$r% per week"
        InterestRatePeriod.MONTHLY -> "$r% per month"
        InterestRatePeriod.QUARTERLY -> "$r% per 3 months"
        InterestRatePeriod.HALF_YEARLY -> "$r% per 6 months"
        InterestRatePeriod.YEARLY -> "$r% per year"
        InterestRatePeriod.CUSTOM -> "$r% every ${customDays ?: 0} days"
    }
}

/** Builds answers from the live portfolio and engine. It only reads. */
class LedgerQueryService(private val ledger: LedgerGateway) {

    private class Builder {
        val lines = ArrayList<AnswerLine>()
        val allowed = HashSet<Long>()
        fun money(label: String, m: Money) { lines += AnswerLine(label, m.formatInr()); allowed += m.paise; allowed += m.paise.let { it / 100 * 100 } }
        fun text(label: String, value: String) { lines += AnswerLine(label, value) }
    }

    private fun answer(title: String, summary: String, b: Builder, loanId: String? = null, extraFacts: String = "") = QueryAnswer(
        title = title, summary = summary, lines = b.lines,
        facts = (listOf("Question topic: $title") + b.lines.map { "${it.label}: ${it.value}" } + listOfNotNull(extraFacts.takeIf { it.isNotBlank() })).joinToString("\n"),
        allowedPaise = b.allowed, loanId = loanId,
    )

    suspend fun answer(query: LedgerQuery): QueryAnswer {
        val view = ledger.portfolio()
        val s = view.summary
        fun borrower(id: String) = view.borrowers.firstOrNull { it.borrower.id == id }
        return when (query) {
            LedgerQuery.TotalLent -> {
                val b = Builder()
                b.money("Total lent", s.totalLent); b.money("Repayments received", s.totalRepaymentsReceived)
                b.money("Still owed to you", s.totalOutstanding); b.money("of which principal", s.principalOutstanding); b.money("of which interest", s.interestOwed)
                b.text("Open loans", s.openLoans.toString())
                answer("Total lent", if (!s.hasAnyLoans) "You haven't recorded any loans yet." else "You have lent ${s.totalLent.formatInr()} in total. ${s.totalRepaymentsReceived.formatInr()} has come back, and ${s.totalOutstanding.formatInr()} is still owed to you.", b)
            }

            is LedgerQuery.Outstanding -> if (query.borrowerId == null) {
                val b = Builder()
                b.money("Total owed to you", s.totalOutstanding); b.money("Principal", s.principalOutstanding); b.money("Interest", s.interestOwed)
                b.text("Open loans", s.openLoans.toString())
                answer("Amount owed to you", if (s.openLoans == 0) "Nobody owes you anything right now." else "In total, ${s.totalOutstanding.formatInr()} is owed to you across ${s.openLoans} open loan${if (s.openLoans == 1) "" else "s"}, including ${s.interestOwed.formatInr()} of interest.", b)
            } else {
                val bs = borrower(query.borrowerId) ?: return notFound()
                val open = bs.loans.filter { it.isOpen }
                val b = Builder()
                b.money("Owed by ${bs.borrower.name}", bs.totalOutstanding)
                open.take(6).forEachIndexed { i, l -> l.balance?.let { bal -> b.money("Loan ${i + 1} (lent ${DateFormatter.format(l.loan.lendingDate)}): principal left", bal.outstandingPrincipal); b.money("Loan ${i + 1}: interest", bal.totalInterest) } }
                answer("Amount owed by ${bs.borrower.name}", if (open.isEmpty()) "${bs.borrower.name} has no open loans." else "${bs.borrower.name} currently owes you ${bs.totalOutstanding.formatInr()}, including the calculated interest.", b)
            }

            LedgerQuery.TopBorrowers -> {
                val ranked = view.borrowers.filter { it.openLoanCount > 0 }.sortedByDescending { it.totalOutstanding.paise }.take(5)
                val b = Builder()
                ranked.forEach { b.money(it.borrower.name, it.totalOutstanding) }
                answer("Who owes you the most", if (ranked.isEmpty()) "Nobody owes you anything right now." else "${ranked.first().borrower.name} owes you the most: ${ranked.first().totalOutstanding.formatInr()}.", b)
            }

            LedgerQuery.ActiveBorrowerCount -> {
                val active = view.borrowers.filter { !it.borrower.isArchived }
                val withOpen = active.count { it.openLoanCount > 0 }
                val b = Builder()
                b.text("Borrowers with open loans", withOpen.toString()); b.text("All active borrowers", active.size.toString()); b.text("Open loans", s.openLoans.toString())
                answer("Active borrowers", "You have $withOpen borrower${if (withOpen == 1) "" else "s"} with open loans, out of ${active.size} in your ledger.", b)
            }

            is LedgerQuery.BorrowerDetails -> {
                val bs = borrower(query.borrowerId) ?: return notFound()
                val b = Builder()
                b.text("Loans", bs.loans.count { it.status.countsInTotals }.toString()); b.text("Open loans", bs.openLoanCount.toString())
                b.money("Total lent", bs.totalLent); b.money("Total repaid", bs.totalRepaid); b.money("Owed now", bs.totalOutstanding)
                if (bs.hasOverdue) b.text("Overdue", "Yes")
                answer("${bs.borrower.name}", "${bs.borrower.name} has ${bs.openLoanCount} open loan${if (bs.openLoanCount == 1) "" else "s"}. You lent ${bs.totalLent.formatInr()}, they repaid ${bs.totalRepaid.formatInr()}, and ${bs.totalOutstanding.formatInr()} is owed now.", b)
            }

            is LedgerQuery.LoanDetails -> {
                val bs = borrower(query.borrowerId) ?: return notFound()
                val loans = bs.loans.filter { it.status.countsInTotals }.sortedByDescending { it.loan.lendingDate }.take(6)
                val b = Builder()
                loans.forEachIndexed { i, l -> loanLines(b, i + 1, l) }
                answer("${bs.borrower.name}'s loans", if (loans.isEmpty()) "${bs.borrower.name} has no loans yet." else "${bs.borrower.name} has ${loans.size} loan${if (loans.size == 1) "" else "s"}; ${bs.totalOutstanding.formatInr()} is owed in total.", b)
            }

            LedgerQuery.Overdue -> {
                val overdue = view.loans.filter { it.status == LoanStatus.OVERDUE }.sortedByDescending { it.outstanding.paise }.take(8)
                val b = Builder()
                overdue.forEach { l -> b.money("${l.borrowerName}" + (l.loan.maturityDate?.let { " (due ${DateFormatter.format(it)})" } ?: ""), l.outstanding) }
                val total = overdue.fold(Money.ZERO) { acc, l -> acc + l.outstanding }
                if (overdue.size > 1) b.money("Total overdue", total)
                answer("Overdue loans", if (overdue.isEmpty()) "None of your loans are overdue." else "${overdue.size} loan${if (overdue.size == 1) " is" else "s are"} overdue, totalling ${total.formatInr()}.", b)
            }

            is LedgerQuery.Interest -> interest(query.period, view.loans, title = periodTitle(query.period))
            is LedgerQuery.Monthly -> monthly(query.month, view.loans)

            is LedgerQuery.RepaymentHistory -> {
                val bs = borrower(query.borrowerId) ?: return notFound()
                val rows = bs.loans.flatMap { l -> ledger.repayments(l.loan.id) }.sortedWith(compareByDescending { it.repaymentDate }).take(10)
                val b = Builder()
                rows.forEach { r -> b.money(DateFormatter.format(r.repaymentDate), r.amount) }
                val total = rows.fold(Money.ZERO) { acc, r -> acc + r.amount }
                answer("${bs.borrower.name}'s repayments", if (rows.isEmpty()) "${bs.borrower.name} hasn't made any repayments yet." else "${bs.borrower.name} has made ${rows.size} recent repayment${if (rows.size == 1) "" else "s"}, ${total.formatInr()} in total. The latest was ${rows.first().amount.formatInr()} on ${DateFormatter.format(rows.first().repaymentDate)}.", b)
            }

            is LedgerQuery.ExplainInterest -> explain(query.loanId)
        }
    }

    private fun notFound() = QueryAnswer("Not found", "I couldn't find that record.", emptyList(), "No matching record.", emptySet())

    private fun loanLines(b: Builder, n: Int, l: LoanSummary) {
        val bal = l.balance
        b.text("Loan $n", "lent ${l.loan.principal.formatInr()} on ${DateFormatter.format(l.loan.lendingDate)} (${l.status.name.lowercase()})")
        b.allowed += l.loan.principal.paise
        if (bal != null) {
            b.money("Loan $n owed now", bal.totalOutstanding)
            b.text("Loan $n rate", rateLabel(bal.effectiveRate.ratePercent, bal.effectiveRate.ratePeriod, bal.effectiveRate.customPeriodDays))
        }
    }

    // ------------------------------------------------------------------ interest and monthly summaries

    private fun periodTitle(p: TimePeriod) = when (p) {
        TimePeriod.TODAY -> "Interest today"; TimePeriod.THIS_MONTH -> "Interest this month"; TimePeriod.LAST_MONTH -> "Interest last month"
        TimePeriod.THIS_YEAR -> "Interest this year"; TimePeriod.ALL_TIME -> "Interest so far"
    }

    private fun range(p: TimePeriod): Pair<LocalDate, LocalDate>? {
        val t = ledger.today
        return when (p) {
            TimePeriod.TODAY -> t to t
            TimePeriod.THIS_MONTH -> t.withDayOfMonth(1) to t
            TimePeriod.LAST_MONTH -> YearMonth.from(t).minusMonths(1).let { it.atDay(1) to it.atEndOfMonth() }
            TimePeriod.THIS_YEAR -> t.withDayOfYear(1) to t
            TimePeriod.ALL_TIME -> null
        }
    }

    /** Cumulative interest earned (still owed + already paid) on a date; 0 before the loan exists. */
    private suspend fun cumulativeInterest(l: LoanSummary, date: LocalDate): Money {
        if (date.isBefore(l.loan.lendingDate)) return Money.ZERO
        return when (val r = ledger.balanceOn(l.loan.id, date)) {
            is DomainResult.Success -> r.value.totalInterest + r.value.interestPaid
            is DomainResult.Failure -> Money.ZERO
        }
    }

    private suspend fun interest(period: TimePeriod, loans: List<LoanSummary>, title: String): QueryAnswer {
        val counted = loans.filter { it.status.countsInTotals }
        val b = Builder()
        val range = range(period)
        var received = Money.ZERO
        var accrued = Money.ZERO
        for (l in counted) {
            val reps = ledger.repayments(l.loan.id)
            val r = if (range == null) reps else reps.filter { !it.repaymentDate.isBefore(range.first) && !it.repaymentDate.isAfter(range.second) }
            received += r.fold(Money.ZERO) { acc, x -> acc + x.allocationToInterest }
            accrued += if (range == null) cumulativeInterest(l, ledger.today)
            else (cumulativeInterest(l, range.second) - cumulativeInterest(l, range.first.minusDays(1)))
        }
        val owed = counted.filter { it.isOpen }.fold(Money.ZERO) { acc, l -> acc + (l.balance?.totalInterest ?: Money.ZERO) }
        b.money(if (range == null) "Interest earned so far (accrued)" else "Interest accrued in this period", accrued)
        b.money("Interest actually received", received)
        b.money("Interest still owed to you", owed)
        val label = when (period) { TimePeriod.ALL_TIME -> "so far"; TimePeriod.TODAY -> "today"; TimePeriod.THIS_MONTH -> "this month"; TimePeriod.LAST_MONTH -> "last month"; TimePeriod.THIS_YEAR -> "this year" }
        return answer(title, if (counted.isEmpty()) "You haven't recorded any loans yet." else "Interest $label: ${accrued.formatInr()} has accrued and ${received.formatInr()} has actually been received. ${owed.formatInr()} of interest is still owed to you.", b)
    }

    private suspend fun monthly(month: YearMonth, loans: List<LoanSummary>): QueryAnswer {
        val counted = loans.filter { it.status.countsInTotals }
        val from = month.atDay(1); val to = month.atEndOfMonth().let { if (it.isAfter(ledger.today)) ledger.today else it }
        val lent = counted.filter { YearMonth.from(it.loan.lendingDate) == month }
        val lentTotal = lent.fold(Money.ZERO) { acc, l -> acc + l.loan.principal }
        var received = Money.ZERO; var toInterest = Money.ZERO; var accrued = Money.ZERO
        for (l in counted) {
            val reps = ledger.repayments(l.loan.id).filter { !it.repaymentDate.isBefore(from) && !it.repaymentDate.isAfter(to) }
            received += reps.fold(Money.ZERO) { acc, r -> acc + r.amount }
            toInterest += reps.fold(Money.ZERO) { acc, r -> acc + r.allocationToInterest }
            accrued += cumulativeInterest(l, to) - cumulativeInterest(l, from.minusDays(1))
        }
        val b = Builder()
        b.text("New loans", lent.size.toString()); b.money("Lent", lentTotal); b.money("Repayments received", received)
        b.money("of which interest", toInterest); b.money("Interest accrued", accrued)
        val name = "${month.month.name.lowercase().replaceFirstChar { it.uppercase() }} ${month.year}"
        return answer("Summary for $name", "In $name you lent ${lentTotal.formatInr()} across ${lent.size} new loan${if (lent.size == 1) "" else "s"} and received ${received.formatInr()} in repayments. ${accrued.formatInr()} of interest accrued.", b)
    }

    // ------------------------------------------------------------------ explanation of one loan's interest

    private suspend fun explain(loanId: String): QueryAnswer {
        val d = ledger.loanDetail(loanId) ?: return notFound()
        val bal = d.balance ?: return QueryAnswer("Interest", "I couldn't calculate this loan right now.", emptyList(), "The calculation failed.", emptySet(), loanId)
        val c = d.currentConfiguration
        val b = Builder()
        b.money("Amount lent", d.loan.principal)
        b.text("Lent on", DateFormatter.format(d.loan.lendingDate))
        b.text("Days since lending", d.daysElapsed.toString())
        b.text("Interest rate", rateLabel(c.rate, c.ratePeriod, c.customPeriodDays))
        b.text("Interest type", if (c.calculationType.name == "SIMPLE") "Simple (only on the principal)" else "Compound, added to the balance ${c.compoundingFrequency.name.lowercase().replace('_', ' ')}")
        b.text("Day counting", when (c.dayCountConvention.name) { "THIRTY_360" -> "30/360 (every month counts as 30 days)"; "ACTUAL_365" -> "actual days in a 365-day year"; "ACTUAL_360" -> "actual days in a 360-day year"; else -> "actual days" })
        b.text("Repayments go first to", when (c.repaymentAllocation.name) { "INTEREST_FIRST" -> "interest, then principal"; "PRINCIPAL_FIRST" -> "principal, then interest"; else -> "interest and principal in proportion" })
        b.money("Repaid so far", bal.totalRepayments); b.money("of which interest", bal.interestPaid)
        b.money("Principal still owed", bal.outstandingPrincipal)
        b.money("Interest accrued", bal.accruedInterest)
        if (!bal.capitalizedInterest.isZero) b.money("Interest added to the balance", bal.capitalizedInterest)
        b.money("Total owed now", bal.totalOutstanding)
        val name = d.borrower.name
        val summary = "$name's loan of ${d.loan.principal.formatInr()} (lent ${DateFormatter.format(d.loan.lendingDate)}) earns ${rateLabel(c.rate, c.ratePeriod, c.customPeriodDays)}, " +
            (if (c.calculationType.name == "SIMPLE") "as simple interest on the principal" else "compounded") +
            ". After ${d.daysElapsed} days, ${bal.totalInterest.formatInr()} of interest is owed and ${bal.interestPaid.formatInr()} has been paid. In total ${bal.totalOutstanding.formatInr()} is owed now."
        return answer("How $name's interest works", summary, b, loanId)
    }
}
