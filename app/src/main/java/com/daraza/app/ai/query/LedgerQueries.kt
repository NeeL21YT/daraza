package com.daraza.app.ai.query

import com.daraza.app.ai.AiStrings
import com.daraza.app.ai.action.LedgerGateway
import com.daraza.app.ai.intent.TimePeriod
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.model.BorrowerSummary
import com.daraza.app.domain.model.InterestPrincipalBasis
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanSummary
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.NewRepayment
import com.daraza.app.domain.model.PaymentMethod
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
    data class Outstanding(val borrowerId: String?, val asOfDate: LocalDate? = null, val borrowerIds: List<String> = emptyList()) : LedgerQuery
    data object TopBorrowers : LedgerQuery
    data object ActiveBorrowerCount : LedgerQuery
    data class BorrowerDetails(val borrowerId: String) : LedgerQuery
    data class LoanDetails(val borrowerId: String) : LedgerQuery
    data object Overdue : LedgerQuery
    /** "How much interest am I getting per day / month / year?": the run-rate of the open loans from today, if nothing is repaid. */
    data class InterestRate(val unit: InterestUnit, val borrowerId: String? = null, val borrowerIds: List<String> = emptyList()) : LedgerQuery
    data class Interest(val period: TimePeriod, val borrowerId: String? = null, val asOfDate: LocalDate? = null, val borrowerIds: List<String> = emptyList()) : LedgerQuery
    data class Monthly(val month: YearMonth) : LedgerQuery
    data class RepaymentHistory(val borrowerId: String) : LedgerQuery
    data class ExplainInterest(val loanId: String) : LedgerQuery
    data class SimulateRepayment(
        val loanId: String,
        val amountPaise: Long,
        val repaymentDate: LocalDate,
        val principalBasis: InterestPrincipalBasis = InterestPrincipalBasis.REMAINING_PRINCIPAL,
        val projectionDate: LocalDate? = null,
    ) : LedgerQuery
}

/** The time unit of a run-rate question. */
enum class InterestUnit { DAY, WEEK, MONTH, YEAR }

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

fun rateLabel(rate: BigDecimal, period: InterestRatePeriod, customDays: Int?): String =
    AiStrings.rateLabel(rate, period, customDays, hi = false)

/** Builds answers from the live portfolio and engine. It only reads. */
class LedgerQueryService(
    private val ledger: LedgerGateway,
    private val isHindi: suspend () -> Boolean = { false },
) {

    private class Builder {
        val lines = ArrayList<AnswerLine>()
        val allowed = HashSet<Long>()
        fun allow(m: Money) { allowed += m.paise; allowed += m.paise.let { it / 100 * 100 } }
        fun money(label: String, m: Money) { lines += AnswerLine(label, m.formatInr()); allow(m) }
        fun text(label: String, value: String) { lines += AnswerLine(label, value) }
    }

    private fun answer(title: String, summary: String, b: Builder, loanId: String? = null, extraFacts: String = "") = QueryAnswer(
        title = title, summary = summary, lines = b.lines,
        facts = (listOf("Question topic: $title") + b.lines.map { "${it.label}: ${it.value}" } + listOfNotNull(extraFacts.takeIf { it.isNotBlank() })).joinToString("\n"),
        allowedPaise = b.allowed, loanId = loanId,
    )

    suspend fun answer(query: LedgerQuery, forceHindi: Boolean? = null): QueryAnswer {
        val hi = forceHindi ?: isHindi()
        val view = ledger.portfolio()
        val s = view.summary
        fun borrower(id: String) = view.borrowers.firstOrNull { it.borrower.id == id }
        return when (query) {
            LedgerQuery.TotalLent -> {
                val b = Builder()
                b.money(AiStrings.tr(hi, "Total lent", "कुल दिया गया"), s.totalLent)
                b.money(AiStrings.tr(hi, "Repayments received", "प्राप्त भुगतान"), s.totalRepaymentsReceived)
                b.money(AiStrings.tr(hi, "Still owed to you", "कुल बकाया"), s.totalOutstanding)
                b.money(AiStrings.tr(hi, "of which principal", "जिसमें मूलधन"), s.principalOutstanding)
                b.money(AiStrings.tr(hi, "of which interest", "जिसमें ब्याज"), s.interestOwed)
                b.text(AiStrings.tr(hi, "Open loans", "सक्रिय कर्ज़"), s.openLoans.toString())
                answer(
                    AiStrings.tr(hi, "Total lent", "कुल दिया गया पैसा"),
                    if (!s.hasAnyLoans) AiStrings.tr(hi, "You haven't recorded any loans yet.", "आपने अभी तक कोई कर्ज़ दर्ज नहीं किया है।")
                    else AiStrings.tr(
                        hi,
                        "You have lent ${s.totalLent.formatInr()} in total. ${s.totalRepaymentsReceived.formatInr()} has come back, and ${s.totalOutstanding.formatInr()} is still owed to you.",
                        "आपने कुल ${s.totalLent.formatInr()} उधार दिए हैं। ${s.totalRepaymentsReceived.formatInr()} वापस आ चुके हैं और ${s.totalOutstanding.formatInr()} अभी भी बकाया हैं।",
                    ),
                    b,
                )
            }

            is LedgerQuery.Outstanding -> outstanding(view, query.borrowerId, query.borrowerIds, query.asOfDate, hi)

            LedgerQuery.TopBorrowers -> {
                val ranked = view.borrowers.filter { it.openLoanCount > 0 }.sortedByDescending { it.totalOutstanding.paise }.take(5)
                val b = Builder()
                ranked.forEach { b.money(it.borrower.name, it.totalOutstanding) }
                answer(
                    AiStrings.tr(hi, "Who owes you the most", "सबसे ज़्यादा बकाया किस पर है"),
                    if (ranked.isEmpty()) AiStrings.tr(hi, "Nobody owes you anything right now.", "अभी किसी पर कोई पैसा बकाया नहीं है।")
                    else AiStrings.tr(
                        hi,
                        "${ranked.first().borrower.name} owes you the most: ${ranked.first().totalOutstanding.formatInr()}.",
                        "${ranked.first().borrower.name} पर सबसे ज़्यादा बकाया है: ${ranked.first().totalOutstanding.formatInr()}।",
                    ),
                    b,
                )
            }

            LedgerQuery.ActiveBorrowerCount -> {
                val active = view.borrowers.filter { !it.borrower.isArchived }
                val withOpen = active.count { it.openLoanCount > 0 }
                val b = Builder()
                b.text(AiStrings.tr(hi, "Borrowers with open loans", "सक्रिय कर्ज़ वाले उधारकर्ता"), withOpen.toString())
                b.text(AiStrings.tr(hi, "All active borrowers", "कुल सक्रिय उधारकर्ता"), active.size.toString())
                b.text(AiStrings.tr(hi, "Open loans", "सक्रिय कर्ज़"), s.openLoans.toString())
                answer(
                    AiStrings.tr(hi, "Active borrowers", "सक्रिय उधारकर्ता"),
                    AiStrings.tr(
                        hi,
                        "You have $withOpen borrower${if (withOpen == 1) "" else "s"} with open loans, out of ${active.size} in your ledger.",
                        "आपके खाते में कुल ${active.size} में से $withOpen उधारकर्ताओं के कर्ज़ अभी सक्रिय हैं।",
                    ),
                    b,
                )
            }

            is LedgerQuery.BorrowerDetails -> {
                val bs = borrower(query.borrowerId) ?: return notFound(hi)
                val b = Builder()
                b.text(AiStrings.tr(hi, "Loans", "कर्ज़"), bs.loans.count { it.status.countsInTotals }.toString())
                b.text(AiStrings.tr(hi, "Open loans", "सक्रिय कर्ज़"), bs.openLoanCount.toString())
                b.money(AiStrings.tr(hi, "Total lent", "कुल दिया गया"), bs.totalLent)
                b.money(AiStrings.tr(hi, "Total repaid", "कुल चुकाया गया"), bs.totalRepaid)
                b.money(AiStrings.tr(hi, "Owed now", "अभी बकाया"), bs.totalOutstanding)
                if (bs.hasOverdue) b.text(AiStrings.tr(hi, "Overdue", "अतिदेय"), AiStrings.tr(hi, "Yes", "हाँ"))
                answer(
                    "${bs.borrower.name}",
                    AiStrings.tr(
                        hi,
                        "${bs.borrower.name} has ${bs.openLoanCount} open loan${if (bs.openLoanCount == 1) "" else "s"}. You lent ${bs.totalLent.formatInr()}, they repaid ${bs.totalRepaid.formatInr()}, and ${bs.totalOutstanding.formatInr()} is owed now.",
                        "${bs.borrower.name} के ${bs.openLoanCount} सक्रिय कर्ज़ हैं। आपने ${bs.totalLent.formatInr()} दिए, उन्होंने ${bs.totalRepaid.formatInr()} चुकाए और अभी ${bs.totalOutstanding.formatInr()} बकाया हैं।",
                    ),
                    b,
                )
            }

            is LedgerQuery.LoanDetails -> {
                val bs = borrower(query.borrowerId) ?: return notFound(hi)
                val loans = bs.loans.filter { it.status.countsInTotals }.sortedByDescending { it.loan.lendingDate }.take(6)
                val b = Builder()
                loans.forEachIndexed { i, l -> loanLines(b, i + 1, l, hi) }
                val summary = when (loans.size) {
                    0 -> AiStrings.tr(hi, "${bs.borrower.name} has no loans yet.", "${bs.borrower.name} का अभी कोई कर्ज़ नहीं है।")
                    1 -> {
                        val l = loans[0]
                        AiStrings.tr(
                            hi,
                            "${bs.borrower.name} took 1 loan of ${l.loan.principal.formatInr()} on ${DateFormatter.format(l.loan.lendingDate)} (${AiStrings.loanStatusLabel(l.status, false)}). ${bs.totalOutstanding.formatInr()} is owed now.",
                            "${bs.borrower.name} ने ${DateFormatter.format(l.loan.lendingDate, true)} को ${l.loan.principal.formatInr()} का 1 कर्ज़ लिया (${AiStrings.loanStatusLabel(l.status, true)})। अभी ${bs.totalOutstanding.formatInr()} बकाया है।",
                        )
                    }
                    else -> {
                        val latest = loans[0]
                        AiStrings.tr(
                            hi,
                            "${bs.borrower.name} has ${loans.size} loans (most recent: ${latest.loan.principal.formatInr()} lent on ${DateFormatter.format(latest.loan.lendingDate)}); ${bs.totalOutstanding.formatInr()} is owed in total.",
                            "${bs.borrower.name} के ${loans.size} कर्ज़ हैं (सबसे नया: ${DateFormatter.format(latest.loan.lendingDate, true)} को ${latest.loan.principal.formatInr()}); कुल ${bs.totalOutstanding.formatInr()} बकाया हैं।",
                        )
                    }
                }
                answer(
                    AiStrings.tr(hi, "${bs.borrower.name}'s loans", "${bs.borrower.name} के कर्ज़"),
                    summary,
                    b,
                )
            }

            LedgerQuery.Overdue -> {
                val overdue = view.loans.filter { it.status == LoanStatus.OVERDUE }.sortedByDescending { it.outstanding.paise }.take(8)
                val b = Builder()
                overdue.forEach { l ->
                    val dueSuffix = l.loan.maturityDate?.let { d ->
                        AiStrings.tr(hi, " (due ${DateFormatter.format(d)})", " (देय ${DateFormatter.format(d, true)})")
                    }.orEmpty()
                    b.money("${l.borrowerName}$dueSuffix", l.outstanding)
                }
                val total = overdue.fold(Money.ZERO) { acc, l -> acc + l.outstanding }
                if (overdue.size > 1) b.money(AiStrings.tr(hi, "Total overdue", "कुल अतिदेय"), total)
                answer(
                    AiStrings.tr(hi, "Overdue loans", "अतिदेय कर्ज़"),
                    if (overdue.isEmpty()) AiStrings.tr(hi, "None of your loans are overdue.", "आपका कोई भी कर्ज़ अतिदेय नहीं है।")
                    else AiStrings.tr(
                        hi,
                        "${overdue.size} loan${if (overdue.size == 1) " is" else "s are"} overdue, totalling ${total.formatInr()}.",
                        "${overdue.size} कर्ज़ अतिदेय हैं, जिनका कुल बकाया ${total.formatInr()} है।",
                    ),
                    b,
                )
            }

            is LedgerQuery.Interest -> interest(query.period, view, query.borrowerId, query.borrowerIds, query.asOfDate, hi)
            is LedgerQuery.InterestRate -> interestRate(query.unit, view, query.borrowerId, query.borrowerIds, hi)
            is LedgerQuery.Monthly -> monthly(query.month, view.loans, hi)

            is LedgerQuery.RepaymentHistory -> {
                val bs = borrower(query.borrowerId) ?: return notFound(hi)
                val rows = bs.loans.flatMap { l -> ledger.repayments(l.loan.id) }.sortedWith(compareByDescending { it.repaymentDate }).take(10)
                val b = Builder()
                rows.forEach { r -> b.money(DateFormatter.format(r.repaymentDate, hi), r.amount) }
                val total = rows.fold(Money.ZERO) { acc, r -> acc + r.amount }
                answer(
                    AiStrings.tr(hi, "${bs.borrower.name}'s repayments", "${bs.borrower.name} के भुगतान"),
                    if (rows.isEmpty()) AiStrings.tr(hi, "${bs.borrower.name} hasn't made any repayments yet.", "${bs.borrower.name} ने अभी तक कोई भुगतान नहीं किया है।")
                    else AiStrings.tr(
                        hi,
                        "${bs.borrower.name} has made ${rows.size} recent repayment${if (rows.size == 1) "" else "s"}, ${total.formatInr()} in total. The latest was ${rows.first().amount.formatInr()} on ${DateFormatter.format(rows.first().repaymentDate)}.",
                        "${bs.borrower.name} ने हाल में ${rows.size} भुगतान किए हैं, कुल ${total.formatInr()}। अंतिम भुगतान ${DateFormatter.format(rows.first().repaymentDate, true)} को ${rows.first().amount.formatInr()} का था।",
                    ),
                    b,
                )
            }

            is LedgerQuery.ExplainInterest -> explain(query.loanId, hi)
            is LedgerQuery.SimulateRepayment -> simulateRepayment(query.loanId, query.amountPaise, query.repaymentDate, query.principalBasis, hi, query.projectionDate)
        }
    }

    private fun notFound(hi: Boolean) = QueryAnswer(
        AiStrings.tr(hi, "Not found", "रिकॉर्ड नहीं मिला"),
        AiStrings.tr(hi, "I couldn't find that record.", "यह रिकॉर्ड नहीं मिल सका।"),
        emptyList(),
        "No matching record.",
        emptySet(),
    )

    private fun loanLines(b: Builder, n: Int, l: LoanSummary, hi: Boolean) {
        val bal = l.balance
        val loanPrefix = AiStrings.tr(hi, "Loan $n", "कर्ज़ $n")
        b.text(
            loanPrefix,
            AiStrings.tr(
                hi,
                "lent ${l.loan.principal.formatInr()} on ${DateFormatter.format(l.loan.lendingDate)} (${AiStrings.loanStatusLabel(l.status, false)})",
                "${DateFormatter.format(l.loan.lendingDate, true)} को ${l.loan.principal.formatInr()} (${AiStrings.loanStatusLabel(l.status, true)})",
            ),
        )
        b.allowed += l.loan.principal.paise
        if (bal != null) {
            b.money(AiStrings.tr(hi, "$loanPrefix owed now", "$loanPrefix अभी बकाया"), bal.totalOutstanding)
            b.text(AiStrings.tr(hi, "$loanPrefix rate", "$loanPrefix ब्याज दर"), AiStrings.rateLabel(bal.effectiveRate.ratePercent, bal.effectiveRate.ratePeriod, bal.effectiveRate.customPeriodDays, hi))
        }
    }

    private sealed interface QueryScope {
        data object All : QueryScope
        data class Single(val borrower: BorrowerSummary) : QueryScope
        data class Multi(val borrowers: List<BorrowerSummary>) : QueryScope
        data object NotFound : QueryScope
    }

    private fun resolveScope(view: com.daraza.app.domain.model.PortfolioView, borrowerId: String?, borrowerIds: List<String>): QueryScope {
        if (borrowerId != null) {
            return view.borrowers.firstOrNull { it.borrower.id == borrowerId }?.let(QueryScope::Single) ?: QueryScope.NotFound
        }
        val distinct = borrowerIds.distinct()
        if (distinct.size == 1) {
            return view.borrowers.firstOrNull { it.borrower.id == distinct.single() }?.let(QueryScope::Single) ?: QueryScope.NotFound
        }
        if (distinct.size > 1) {
            val matched = distinct.mapNotNull { id -> view.borrowers.firstOrNull { it.borrower.id == id } }
            return if (matched.size == distinct.size) QueryScope.Multi(matched) else QueryScope.NotFound
        }
        return QueryScope.All
    }

    private fun joinNames(borrowers: List<BorrowerSummary>, hi: Boolean): String = when (borrowers.size) {
        0 -> ""
        1 -> borrowers[0].borrower.name
        2 -> "${borrowers[0].borrower.name}${if (hi) " और " else " and "}${borrowers[1].borrower.name}"
        else -> "${borrowers.dropLast(1).joinToString(", ") { it.borrower.name }}${if (hi) " और " else ", and "}${borrowers.last().borrower.name}"
    }

    private suspend fun outstanding(
        view: com.daraza.app.domain.model.PortfolioView,
        borrowerId: String?,
        borrowerIds: List<String>,
        asOfDate: LocalDate?,
        hi: Boolean,
    ): QueryAnswer {
        val today = ledger.today
        val scope = resolveScope(view, borrowerId, borrowerIds)
        if (scope == QueryScope.NotFound) return notFound(hi)
        val single = (scope as? QueryScope.Single)?.borrower
        val multi = (scope as? QueryScope.Multi)?.borrowers
        val whoName = single?.borrower?.name ?: multi?.let { joinNames(it, hi) }
        val scopedLoans = when (scope) {
            QueryScope.All -> view.loans
            is QueryScope.Single -> scope.borrower.loans
            is QueryScope.Multi -> scope.borrowers.flatMap { it.loans }
            QueryScope.NotFound -> emptyList()
        }
        val targetDate = asOfDate ?: today
        if (!targetDate.isAfter(today)) {
            return if (single == null) {
                val open = scopedLoans.filter { it.status.countsInTotals && it.isOpen }.sortedBy { it.loan.lendingDate }
                val totalOwed = if (multi == null) view.summary.totalOutstanding else open.fold(Money.ZERO) { acc, l -> acc + l.outstanding }
                val totalPrincipal = if (multi == null) view.summary.principalOutstanding else open.fold(Money.ZERO) { acc, l -> acc + (l.balance?.outstandingPrincipal ?: l.loan.principal) }
                val totalInterest = if (multi == null) view.summary.interestOwed else open.fold(Money.ZERO) { acc, l -> acc + (l.balance?.totalInterest ?: Money.ZERO) }
                val openCount = if (multi == null) view.summary.openLoans else open.size
                val b = Builder()
                b.money(AiStrings.tr(hi, "Total owed to you", "कुल बकाया राशि"), totalOwed)
                b.money(AiStrings.tr(hi, "Principal", "मूलधन"), totalPrincipal)
                b.money(AiStrings.tr(hi, "Interest", "ब्याज"), totalInterest)
                b.text(AiStrings.tr(hi, "Open loans", "सक्रिय कर्ज़"), openCount.toString())
                if (open.size in 2..6 || (multi != null && open.size in 1..6)) {
                    open.forEach { l ->
                        val label = AiStrings.tr(
                            hi,
                            "${l.borrowerName} (lent ${DateFormatter.format(l.loan.lendingDate)})",
                            "${l.borrowerName} (${DateFormatter.format(l.loan.lendingDate, true)})",
                        )
                        b.money(label, l.outstanding)
                    }
                }
                val fromWho = whoName?.let { AiStrings.tr(hi, " from $it", " $it पर") }.orEmpty()
                answer(
                    whoName?.let { AiStrings.tr(hi, "Amount owed by $it", "$it पर बकाया") } ?: AiStrings.tr(hi, "Amount owed to you", "बकाया राशि"),
                    if (openCount == 0) AiStrings.tr(hi, "Nobody owes you anything right now.", "अभी किसी पर कोई पैसा बकाया नहीं है।")
                    else AiStrings.tr(
                        hi,
                        "In total, ${totalOwed.formatInr()} is owed to you$fromWho across $openCount open loan${if (openCount == 1) "" else "s"}, including ${totalInterest.formatInr()} of interest.",
                        "$openCount सक्रिय कर्ज़ में$fromWho कुल ${totalOwed.formatInr()} बकाया हैं, जिसमें ${totalInterest.formatInr()} ब्याज शामिल है।",
                    ),
                    b,
                    extraFacts = "Calculation date: As of ${DateFormatter.format(today)} (today).",
                )
            } else {
                val open = single.loans.filter { it.isOpen }
                val b = Builder()
                b.money(AiStrings.tr(hi, "Owed by ${single.borrower.name}", "${single.borrower.name} पर कुल बकाया"), single.totalOutstanding)
                open.take(6).forEachIndexed { i, l ->
                    l.balance?.let { bal ->
                        b.money(
                            AiStrings.tr(
                                hi,
                                "Loan ${i + 1} (lent ${DateFormatter.format(l.loan.lendingDate)}): principal left",
                                "कर्ज़ ${i + 1} (${DateFormatter.format(l.loan.lendingDate, true)}): शेष मूलधन",
                            ),
                            bal.outstandingPrincipal,
                        )
                        b.money(AiStrings.tr(hi, "Loan ${i + 1}: interest", "कर्ज़ ${i + 1}: ब्याज"), bal.totalInterest)
                    }
                }
                answer(
                    AiStrings.tr(hi, "Amount owed by ${single.borrower.name}", "${single.borrower.name} पर बकाया"),
                    if (open.isEmpty()) AiStrings.tr(hi, "${single.borrower.name} has no open loans.", "${single.borrower.name} का कोई सक्रिय कर्ज़ नहीं है।")
                    else AiStrings.tr(
                        hi,
                        "${single.borrower.name} currently owes you ${single.totalOutstanding.formatInr()}, including the calculated interest.",
                        "${single.borrower.name} पर ब्याज सहित अभी कुल ${single.totalOutstanding.formatInr()} बकाया हैं।",
                    ),
                    b,
                    extraFacts = "Calculation date: As of ${DateFormatter.format(today)} (today).",
                )
            }
        }

        val open = scopedLoans.filter { it.status.countsInTotals && it.isOpen }.sortedBy { it.loan.lendingDate }
        val dateText = DateFormatter.format(targetDate, hi)
        val b = Builder()
        if (open.isEmpty()) {
            val emptySummary = if (whoName == null) {
                AiStrings.tr(hi, "You have no open loans, so nobody will owe you anything on $dateText.", "कोई सक्रिय कर्ज़ नहीं है, इसलिए $dateText को कोई बकाया नहीं होगा।")
            } else {
                AiStrings.tr(hi, "$whoName has no open loans.", "$whoName का कोई सक्रिय कर्ज़ नहीं है।")
            }
            return answer(AiStrings.tr(hi, "Projected amount on $dateText", "$dateText को अनुमानित राशि"), emptySummary, b)
        }

        var totalOwed = Money.ZERO
        var totalPrincipal = Money.ZERO
        var totalInterest = Money.ZERO
        var totalIfFixedPaidAtMaturity = Money.ZERO
        var anyFixedMaturedBeforeTarget = false

        data class ProjectedLoan(
            val summary: LoanSummary,
            val atTarget: com.daraza.app.domain.model.LoanBalance,
            val atMaturity: com.daraza.app.domain.model.LoanBalance?,
        )
        val items = ArrayList<ProjectedLoan>(open.size)
        for (l in open) {
            val valDate = maxOf(targetDate, l.loan.lendingDate)
            val bal = (ledger.balanceOn(l.loan.id, valDate) as? DomainResult.Success)?.value ?: l.balance ?: continue
            totalOwed += bal.totalOutstanding
            totalPrincipal += bal.outstandingPrincipal
            totalInterest += bal.totalInterest

            val matDate = l.loan.maturityDate?.takeIf { l.loan.loanType == LoanType.FIXED_TERM && it.isBefore(targetDate) }
            val matBal = matDate?.let { (ledger.balanceOn(l.loan.id, it) as? DomainResult.Success)?.value }
            if (matBal != null) {
                anyFixedMaturedBeforeTarget = true
                totalIfFixedPaidAtMaturity += matBal.totalOutstanding
            } else {
                totalIfFixedPaidAtMaturity += bal.totalOutstanding
            }
            items += ProjectedLoan(l, bal, matBal)
        }

        b.money(AiStrings.tr(hi, "Total by $dateText", "$dateText तक कुल बकाया"), totalOwed)
        b.money(AiStrings.tr(hi, "Principal", "मूलधन"), totalPrincipal)
        b.money(AiStrings.tr(hi, "Interest", "ब्याज"), totalInterest)
        b.text(AiStrings.tr(hi, "Open loans", "सक्रिय कर्ज़"), open.size.toString())
        if (anyFixedMaturedBeforeTarget) {
            b.money(AiStrings.tr(hi, "If fixed loan(s) paid on due date", "नियत अवधि कर्ज़ देय तिथि पर चुकने पर"), totalIfFixedPaidAtMaturity)
        }
        items.take(6).forEachIndexed { idx, item ->
            val l = item.summary
            val prefix = if (single == null) {
                AiStrings.tr(hi, "${l.borrowerName} (lent ${DateFormatter.format(l.loan.lendingDate)})", "${l.borrowerName} (${DateFormatter.format(l.loan.lendingDate, true)})")
            } else {
                AiStrings.tr(hi, "Loan ${idx + 1} (lent ${DateFormatter.format(l.loan.lendingDate)})", "कर्ज़ ${idx + 1} (${DateFormatter.format(l.loan.lendingDate, true)})")
            }
            b.money(AiStrings.tr(hi, "$prefix on $dateText", "$prefix ($dateText को)"), item.atTarget.totalOutstanding)
            item.atMaturity?.let { mb ->
                b.allow(mb.totalOutstanding)
                l.loan.maturityDate?.let { mat ->
                    b.text(
                        AiStrings.tr(hi, "$prefix fixed term", "$prefix (नियत अवधि)"),
                        AiStrings.tr(hi, "Due ${DateFormatter.format(mat)}: ${mb.totalOutstanding.formatInr()} by due date", "देय तिथि ${DateFormatter.format(mat, true)}: ${mb.totalOutstanding.formatInr()}"),
                    )
                }
            }
        }
        val summaryText = if (!hi) {
            val whoSuffix = whoName?.let { " from $it" }.orEmpty()
            val maturityNote = if (anyFixedMaturedBeforeTarget) " If fixed-term loan(s) are repaid on their due date, the total is ${totalIfFixedPaidAtMaturity.formatInr()}." else ""
            "By $dateText, ${totalOwed.formatInr()} is projected$whoSuffix across ${open.size} open loan${if (open.size == 1) "" else "s"} (${totalPrincipal.formatInr()} principal + ${totalInterest.formatInr()} interest, assuming no repayments before then).$maturityNote"
        } else {
            val whoSuffix = whoName?.let { " $it से" }.orEmpty()
            val maturityNote = if (anyFixedMaturedBeforeTarget) " यदि नियत अवधि वाला कर्ज़ देय तिथि पर चुकाया जाता है, तो कुल राशि ${totalIfFixedPaidAtMaturity.formatInr()} होगी।" else ""
            "$dateText तक$whoSuffix ${open.size} सक्रिय कर्ज़ से कुल ${totalOwed.formatInr()} अनुमानित हैं (मूलधन ${totalPrincipal.formatInr()} + ब्याज ${totalInterest.formatInr()}, यदि बीच में कोई भुगतान न हो)।$maturityNote"
        }
        val title = if (whoName == null) {
            AiStrings.tr(hi, "Projected total on $dateText", "$dateText को अनुमानित कुल")
        } else {
            AiStrings.tr(hi, "Projected for $whoName on $dateText", "$dateText को $whoName का अनुमानित बकाया")
        }
        return answer(
            title,
            summaryText,
            b,
            extraFacts = "Calculation date: Projected as of ${DateFormatter.format(targetDate)} assuming no further repayments before then.",
        )
    }

    // ------------------------------------------------------------------ interest and monthly summaries

    private fun periodTitle(p: TimePeriod, hi: Boolean) = if (!hi) {
        when (p) {
            TimePeriod.TODAY -> "Interest today"; TimePeriod.THIS_MONTH -> "Interest this month"; TimePeriod.LAST_MONTH -> "Interest last month"
            TimePeriod.THIS_YEAR -> "Interest this year"; TimePeriod.ALL_TIME -> "Interest so far"
        }
    } else {
        when (p) {
            TimePeriod.TODAY -> "आज का ब्याज"; TimePeriod.THIS_MONTH -> "इस माह का ब्याज"; TimePeriod.LAST_MONTH -> "पिछले माह का ब्याज"
            TimePeriod.THIS_YEAR -> "इस वर्ष का ब्याज"; TimePeriod.ALL_TIME -> "अब तक का ब्याज"
        }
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

    /**
     * Interest the open loans earn per day, week, month and year starting today, assuming nothing is repaid. Every figure is the engine's
     * own difference between two balances (today and one unit later), so it follows each loan's real rate, day count and compounding.
     */
    private suspend fun interestRate(
        unit: InterestUnit,
        view: com.daraza.app.domain.model.PortfolioView,
        borrowerId: String?,
        borrowerIds: List<String>,
        hi: Boolean,
    ): QueryAnswer {
        val scope = resolveScope(view, borrowerId, borrowerIds)
        if (scope == QueryScope.NotFound) return notFound(hi)
        val single = (scope as? QueryScope.Single)?.borrower
        val multi = (scope as? QueryScope.Multi)?.borrowers
        val whoName = single?.borrower?.name ?: multi?.let { joinNames(it, hi) }
        val loans = when (scope) {
            QueryScope.All -> view.loans
            is QueryScope.Single -> scope.borrower.loans
            is QueryScope.Multi -> scope.borrowers.flatMap { it.loans }
            QueryScope.NotFound -> emptyList()
        }.filter { it.isOpen }
        val title = AiStrings.tr(hi, "Interest you are earning", "आप जो ब्याज कमा रहे हैं")
        if (loans.isEmpty()) {
            val none = if (whoName == null) AiStrings.tr(hi, "You have no open loans earning interest right now.", "अभी आपका कोई सक्रिय कर्ज़ ब्याज नहीं कमा रहा।")
            else AiStrings.tr(hi, "$whoName has no open loans earning interest right now.", "$whoName का कोई सक्रिय कर्ज़ अभी ब्याज नहीं कमा रहा।")
            return answer(title, none, Builder())
        }
        val today = ledger.today
        var day = Money.ZERO; var week = Money.ZERO; var month = Money.ZERO; var year = Money.ZERO
        for (l in loans) {
            val start = (ledger.balanceOn(l.loan.id, today) as? DomainResult.Success)?.value ?: continue
            suspend fun earnedBy(date: LocalDate): Money =
                (ledger.balanceOn(l.loan.id, date) as? DomainResult.Success)?.value?.let { (it.totalInterest + it.interestPaid) - (start.totalInterest + start.interestPaid) } ?: Money.ZERO
            day += earnedBy(today.plusDays(1)); week += earnedBy(today.plusWeeks(1)); month += earnedBy(today.plusMonths(1)); year += earnedBy(today.plusYears(1))
        }
        val b = Builder()
        b.money(AiStrings.tr(hi, "Per day", "प्रति दिन"), day)
        b.money(AiStrings.tr(hi, "Per week", "प्रति सप्ताह"), week)
        b.money(AiStrings.tr(hi, "Per month", "प्रति माह"), month)
        b.money(AiStrings.tr(hi, "Per year", "प्रति वर्ष"), year)
        b.text(AiStrings.tr(hi, "Open loans counted", "गिने गए सक्रिय कर्ज़"), loans.size.toString())
        val asked = when (unit) { InterestUnit.DAY -> day; InterestUnit.WEEK -> week; InterestUnit.MONTH -> month; InterestUnit.YEAR -> year }
        val unitEn = when (unit) { InterestUnit.DAY -> "per day"; InterestUnit.WEEK -> "per week"; InterestUnit.MONTH -> "per month"; InterestUnit.YEAR -> "per year" }
        val unitHi = when (unit) { InterestUnit.DAY -> "प्रति दिन"; InterestUnit.WEEK -> "प्रति सप्ताह"; InterestUnit.MONTH -> "प्रति माह"; InterestUnit.YEAR -> "प्रति वर्ष" }
        val from = whoName?.let { " from $it" }.orEmpty()
        val fromHi = whoName?.let { " $it से" }.orEmpty()
        val summary = AiStrings.tr(
            hi,
            "Your open loans$from earn about ${asked.formatInr()} $unitEn in interest, as of today and if nothing is repaid.",
            "आपके सक्रिय कर्ज़$fromHi आज की स्थिति में, बिना किसी भुगतान के, लगभग ${asked.formatInr()} $unitHi ब्याज कमा रहे हैं।",
        )
        return answer(title, summary, b, loanId = loans.singleOrNull()?.loan?.id, extraFacts = "Assumes no repayments. Asked for: $unitEn.")
    }

    private suspend fun interest(
        period: TimePeriod,
        view: com.daraza.app.domain.model.PortfolioView,
        borrowerId: String?,
        borrowerIds: List<String>,
        asOfDate: LocalDate?,
        hi: Boolean,
    ): QueryAnswer {
        val scope = resolveScope(view, borrowerId, borrowerIds)
        if (scope == QueryScope.NotFound) return notFound(hi)
        val single = (scope as? QueryScope.Single)?.borrower
        val multi = (scope as? QueryScope.Multi)?.borrowers
        val whoName = single?.borrower?.name ?: multi?.let { joinNames(it, hi) }
        val counted = when (scope) {
            QueryScope.All -> view.loans
            is QueryScope.Single -> scope.borrower.loans
            is QueryScope.Multi -> scope.borrowers.flatMap { it.loans }
            QueryScope.NotFound -> emptyList()
        }.filter { it.status.countsInTotals }
        val b = Builder()
        val today = ledger.today
        if (asOfDate != null && asOfDate.isAfter(today)) {
            val dateText = DateFormatter.format(asOfDate, hi)
            val whoPrefix = whoName?.let { "$it: " }.orEmpty()
            if (counted.isEmpty()) {
                return answer(
                    AiStrings.tr(hi, "Projected interest by $dateText", "$dateText तक अनुमानित ब्याज"),
                    if (whoName == null) AiStrings.tr(hi, "You haven't recorded any loans yet.", "आपने अभी तक कोई कर्ज़ दर्ज नहीं किया है।")
                    else AiStrings.tr(hi, "$whoName has no loans yet.", "$whoName का अभी कोई कर्ज़ नहीं है।"),
                    b,
                )
            }
            var totalEarned = Money.ZERO
            var totalReceived = Money.ZERO
            var totalOwed = Money.ZERO
            var totalIfFixedPaidAtMaturity = Money.ZERO
            var anyFixedMaturedBeforeTarget = false

            data class ProjectedInterest(val loan: LoanSummary, val earned: Money, val owed: Money, val atMaturityEarned: Money?)
            val rows = ArrayList<ProjectedInterest>(counted.size)
            for (l in counted.sortedBy { it.loan.lendingDate }) {
                val reps = ledger.repayments(l.loan.id)
                val received = reps.fold(Money.ZERO) { acc, x -> acc + x.allocationToInterest }
                totalReceived += received
                if (!l.isOpen) {
                    val earned = cumulativeInterest(l, today)
                    totalEarned += earned
                    totalIfFixedPaidAtMaturity += earned
                    rows += ProjectedInterest(l, earned, Money.ZERO, null)
                } else {
                    val valDate = maxOf(asOfDate, l.loan.lendingDate)
                    val bal = (ledger.balanceOn(l.loan.id, valDate) as? DomainResult.Success)?.value
                    val earned = bal?.let { it.totalInterest + it.interestPaid } ?: cumulativeInterest(l, valDate)
                    val owed = bal?.totalInterest ?: Money.ZERO
                    totalEarned += earned
                    totalOwed += owed

                    val matDate = l.loan.maturityDate?.takeIf { l.loan.loanType == LoanType.FIXED_TERM && it.isBefore(asOfDate) }
                    val matEarned = matDate?.let { cumulativeInterest(l, it) }
                    if (matEarned != null) {
                        anyFixedMaturedBeforeTarget = true
                        totalIfFixedPaidAtMaturity += matEarned
                    } else {
                        totalIfFixedPaidAtMaturity += earned
                    }
                    rows += ProjectedInterest(l, earned, owed, matEarned)
                }
            }
            b.money("${whoPrefix}${AiStrings.tr(hi, "Projected interest by $dateText", "$dateText तक अनुमानित ब्याज")}", totalEarned)
            b.money(AiStrings.tr(hi, "Interest still owed on $dateText", "$dateText को बकाया ब्याज"), totalOwed)
            b.money(AiStrings.tr(hi, "Interest actually received", "अब तक प्राप्त ब्याज"), totalReceived)
            if (anyFixedMaturedBeforeTarget) {
                b.money(AiStrings.tr(hi, "If fixed loan(s) paid on due date", "नियत अवधि कर्ज़ देय तिथि पर चुकने पर"), totalIfFixedPaidAtMaturity)
            }
            if (rows.size <= 6) {
                rows.filter { it.loan.isOpen || !it.earned.isZero }.forEachIndexed { idx, item ->
                    val l = item.loan
                    val label = if (single == null) "${l.borrowerName} (${l.loan.principal.formatInr()})" else "${AiStrings.tr(hi, "Loan ${idx + 1}", "कर्ज़ ${idx + 1}")} (${l.loan.principal.formatInr()})"
                    b.money(AiStrings.tr(hi, "$label: interest by $dateText", "$label: $dateText तक ब्याज"), item.earned)
                    item.atMaturityEarned?.let { me ->
                        b.allow(me)
                        l.loan.maturityDate?.let { mat ->
                            b.text(
                                AiStrings.tr(hi, "$label fixed term", "$label (नियत अवधि)"),
                                AiStrings.tr(hi, "Due ${DateFormatter.format(mat)}: ${me.formatInr()} by due date", "देय तिथि ${DateFormatter.format(mat, true)}: ${me.formatInr()}"),
                            )
                        }
                    }
                }
            }
            val summary = if (!hi) {
                val whoText = whoName?.let { " from $it" }.orEmpty()
                val maturityNote = if (anyFixedMaturedBeforeTarget) " If fixed-term loan(s) close on their due date, total interest is ${totalIfFixedPaidAtMaturity.formatInr()}." else ""
                "By $dateText, you will earn ${totalEarned.formatInr()} in interest$whoText (${totalReceived.formatInr()} received so far, ${totalOwed.formatInr()} still owed on $dateText, assuming no repayments before then).$maturityNote"
            } else {
                val whoText = whoName?.let { " ($it)" }.orEmpty()
                val maturityNote = if (anyFixedMaturedBeforeTarget) " यदि नियत अवधि वाला कर्ज़ देय तिथि पर बंद हो जाता है, तो कुल ब्याज ${totalIfFixedPaidAtMaturity.formatInr()} होगा।" else ""
                "$dateText तक$whoText कुल ${totalEarned.formatInr()} ब्याज बनेगा (अब तक ${totalReceived.formatInr()} प्राप्त, $dateText को ${totalOwed.formatInr()} बकाया, यदि बीच में कोई भुगतान न हो)।$maturityNote"
            }
            return answer(
                AiStrings.tr(hi, "Projected interest by $dateText", "$dateText तक अनुमानित ब्याज"),
                summary,
                b,
                extraFacts = "Calculation date: Projected through ${DateFormatter.format(asOfDate)} assuming no further repayments before then.",
            )
        }

        val title = whoName?.let { "$it: ${periodTitle(period, hi)}" } ?: periodTitle(period, hi)
        val range = range(period)
        var received = Money.ZERO
        var accrued = Money.ZERO
        for (l in counted) {
            val reps = ledger.repayments(l.loan.id)
            val r = if (range == null) reps else reps.filter { !it.repaymentDate.isBefore(range.first) && !it.repaymentDate.isAfter(range.second) }
            received += r.fold(Money.ZERO) { acc, x -> acc + x.allocationToInterest }
            accrued += if (range == null) cumulativeInterest(l, today)
            else (cumulativeInterest(l, range.second) - cumulativeInterest(l, range.first.minusDays(1)))
        }
        val owed = counted.filter { it.isOpen }.fold(Money.ZERO) { acc, l -> acc + (l.balance?.totalInterest ?: Money.ZERO) }
        b.money(
            if (range == null) AiStrings.tr(hi, "Interest earned so far (accrued)", "अब तक अर्जित (जुड़ा) ब्याज")
            else AiStrings.tr(hi, "Interest accrued in this period", "इस अवधि में जुड़ा ब्याज"),
            accrued,
        )
        b.money(AiStrings.tr(hi, "Interest actually received", "वास्तव में प्राप्त ब्याज"), received)
        b.money(AiStrings.tr(hi, "Interest still owed to you", "अभी बकाया ब्याज"), owed)
        val summary = if (!hi) {
            val label = when (period) { TimePeriod.ALL_TIME -> "so far"; TimePeriod.TODAY -> "today"; TimePeriod.THIS_MONTH -> "this month"; TimePeriod.LAST_MONTH -> "last month"; TimePeriod.THIS_YEAR -> "this year" }
            val whoText = whoName?.let { " for $it" }.orEmpty()
            if (counted.isEmpty()) "You haven't recorded any loans yet." else "Interest $label$whoText: ${accrued.formatInr()} has accrued and ${received.formatInr()} has actually been received. ${owed.formatInr()} of interest is still owed to you."
        } else {
            val label = when (period) { TimePeriod.ALL_TIME -> "अब तक"; TimePeriod.TODAY -> "आज"; TimePeriod.THIS_MONTH -> "इस माह"; TimePeriod.LAST_MONTH -> "पिछले माह"; TimePeriod.THIS_YEAR -> "इस वर्ष" }
            val whoText = whoName?.let { " ($it)" }.orEmpty()
            if (counted.isEmpty()) "आपने अभी तक कोई कर्ज़ दर्ज नहीं किया है।" else "$label$whoText: ${accrued.formatInr()} ब्याज जुड़ा है और ${received.formatInr()} प्राप्त हुआ है। ${owed.formatInr()} ब्याज अभी भी बकाया है।"
        }
        return answer(
            title,
            summary,
            b,
            extraFacts = "Calculation date: As of ${DateFormatter.format(today)} (today).",
        )
    }

    private suspend fun monthly(month: YearMonth, loans: List<LoanSummary>, hi: Boolean): QueryAnswer {
        val counted = loans.filter { it.status.countsInTotals }
        val from = month.atDay(1)
        val today = ledger.today
        val isFutureMonth = month.isAfter(YearMonth.from(today))
        val to = if (isFutureMonth || !month.atEndOfMonth().isAfter(today)) month.atEndOfMonth() else today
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
        b.text(AiStrings.tr(hi, "New loans", "नए कर्ज़"), lent.size.toString())
        b.money(AiStrings.tr(hi, "Lent", "दिया गया"), lentTotal)
        b.money(AiStrings.tr(hi, "Repayments received", "प्राप्त भुगतान"), received)
        b.money(AiStrings.tr(hi, "of which interest", "जिसमें ब्याज"), toInterest)
        b.money(AiStrings.tr(hi, "Interest accrued", "जुड़ा ब्याज"), accrued)
        val name = if (hi) DateFormatter.formatMonthYear(month, true) else "${month.month.name.lowercase().replaceFirstChar { it.uppercase() }} ${month.year}"
        return answer(
            AiStrings.tr(hi, "Summary for $name", "$name का सारांश"),
            AiStrings.tr(
                hi,
                "In $name you lent ${lentTotal.formatInr()} across ${lent.size} new loan${if (lent.size == 1) "" else "s"} and received ${received.formatInr()} in repayments. ${accrued.formatInr()} of interest accrued.",
                "$name में आपने ${lent.size} नए कर्ज़ में ${lentTotal.formatInr()} उधार दिए और भुगतान में ${received.formatInr()} प्राप्त हुए। इस दौरान ${accrued.formatInr()} ब्याज जुड़ा।",
            ),
            b,
        )
    }

    // ------------------------------------------------------------------ explanation of one loan's interest

    private suspend fun explain(loanId: String, hi: Boolean): QueryAnswer {
        val d = ledger.loanDetail(loanId) ?: return notFound(hi)
        val bal = d.balance ?: return QueryAnswer(
            AiStrings.tr(hi, "Interest", "ब्याज"),
            AiStrings.tr(hi, "I couldn't calculate this loan right now.", "इस कर्ज़ की गणना अभी नहीं हो सकी।"),
            emptyList(),
            "The calculation failed.",
            emptySet(),
            loanId,
        )
        val c = d.currentConfiguration
        val b = Builder()
        b.money(AiStrings.tr(hi, "Amount lent", "दी गई राशि"), d.loan.principal)
        b.text(AiStrings.tr(hi, "Lent on", "कर्ज़ देने की तारीख"), DateFormatter.format(d.loan.lendingDate, hi))
        b.text(AiStrings.tr(hi, "Days since lending", "कर्ज़ दिए हुए दिन"), d.daysElapsed.toString())
        b.text(AiStrings.tr(hi, "Interest rate", "ब्याज दर"), AiStrings.rateLabel(c.rate, c.ratePeriod, c.customPeriodDays, hi))
        b.text(
            AiStrings.tr(hi, "Interest type", "ब्याज का प्रकार"),
            if (c.calculationType.name == "SIMPLE") AiStrings.tr(hi, "Simple (only on the principal)", "साधारण (केवल मूलधन पर)")
            else AiStrings.tr(
                hi,
                "Compound, added to the balance ${AiStrings.compoundingLabel(c.compoundingFrequency, false)}",
                "चक्रवृद्धि (${AiStrings.compoundingLabel(c.compoundingFrequency, true)} आधार पर जुड़ता है)",
            ),
        )
        b.text(
            AiStrings.tr(hi, "Day counting", "दिनों की गिनती"),
            when (c.dayCountConvention.name) {
                "THIRTY_360" -> AiStrings.tr(hi, "30/360 (every month counts as 30 days)", "30/360 (हर महीना 30 दिन का गिना जाता है)")
                "ACTUAL_365" -> AiStrings.tr(hi, "actual days in a 365-day year", "365-दिन के वर्ष में वास्तविक दिन")
                "ACTUAL_360" -> AiStrings.tr(hi, "actual days in a 360-day year", "360-दिन के वर्ष में वास्तविक दिन")
                else -> AiStrings.tr(hi, "actual days", "वास्तविक दिन")
            },
        )
        b.text(
            AiStrings.tr(hi, "Repayments go first to", "भुगतान पहले कहाँ जाता है"),
            when (c.repaymentAllocation.name) {
                "INTEREST_FIRST" -> AiStrings.tr(hi, "interest, then principal", "पहले ब्याज, फिर मूलधन")
                "PRINCIPAL_FIRST" -> AiStrings.tr(hi, "principal, then interest", "पहले मूलधन, फिर ब्याज")
                else -> AiStrings.tr(hi, "interest and principal in proportion", "ब्याज और मूलधन में अनुपात के अनुसार")
            },
        )
        b.money(AiStrings.tr(hi, "Repaid so far", "अब तक चुकाया गया"), bal.totalRepayments)
        b.money(AiStrings.tr(hi, "of which interest", "जिसमें ब्याज"), bal.interestPaid)
        b.money(AiStrings.tr(hi, "Principal still owed", "बकाया मूलधन"), bal.outstandingPrincipal)
        b.money(AiStrings.tr(hi, "Interest accrued", "जुड़ा ब्याज"), bal.accruedInterest)
        if (!bal.capitalizedInterest.isZero) b.money(AiStrings.tr(hi, "Interest added to the balance", "मूलधन में जुड़ा ब्याज"), bal.capitalizedInterest)
        b.money(AiStrings.tr(hi, "Total owed now", "अभी कुल बकाया"), bal.totalOutstanding)
        val name = d.borrower.name
        val rateText = AiStrings.rateLabel(c.rate, c.ratePeriod, c.customPeriodDays, hi)
        val summary = if (!hi) {
            "$name's loan of ${d.loan.principal.formatInr()} (lent ${DateFormatter.format(d.loan.lendingDate)}) earns $rateText, " +
                (if (c.calculationType.name == "SIMPLE") "as simple interest on the principal" else "compounded") +
                ". After ${d.daysElapsed} days, ${bal.totalInterest.formatInr()} of interest is owed and ${bal.interestPaid.formatInr()} has been paid. In total ${bal.totalOutstanding.formatInr()} is owed now."
        } else {
            "$name के ${d.loan.principal.formatInr()} के कर्ज़ (तारीख ${DateFormatter.format(d.loan.lendingDate, true)}) पर $rateText से " +
                (if (c.calculationType.name == "SIMPLE") "साधारण ब्याज" else "चक्रवृद्धि ब्याज") +
                " लगता है। ${d.daysElapsed} दिनों के बाद ${bal.totalInterest.formatInr()} ब्याज बकाया है और ${bal.interestPaid.formatInr()} ब्याज चुकाया जा चुका है। अभी कुल ${bal.totalOutstanding.formatInr()} बकाया हैं।"
        }
        return answer(AiStrings.tr(hi, "How $name's interest works", "$name के कर्ज़ के ब्याज का विवरण"), summary, b, loanId)
    }

    // ------------------------------------------------------------------ what-if repayment simulation

    private suspend fun simulateRepayment(
        loanId: String,
        amountPaise: Long,
        repaymentDate: LocalDate,
        principalBasis: InterestPrincipalBasis,
        hi: Boolean,
        projectionDate: LocalDate? = null,
    ): QueryAnswer {
        val detail = ledger.loanDetail(loanId) ?: return notFound(hi)
        val name = detail.borrower.name
        val amount = Money.ofPaise(amountPaise)
        val dateText = DateFormatter.format(repaymentDate, hi)
        val req = NewRepayment(loanId, amount, repaymentDate, PaymentMethod.CASH)
        return when (val r = ledger.simulateRepayment(req, principalBasis, projectionDate)) {
            is DomainResult.Failure -> {
                val b = Builder()
                b.money(AiStrings.tr(hi, "Hypothetical payment ($dateText)", "अनुमानित भुगतान ($dateText)"), amount)
                val summary = when (val err = r.error) {
                    is com.daraza.app.domain.error.DomainError.RepaymentExceedsBalance -> {
                        val owedOnDate = Money.ofPaise(err.outstandingInPaise)
                        val extra = amount - owedOnDate
                        val balOnDate = (ledger.balanceOn(loanId, repaymentDate) as? DomainResult.Success)?.value
                        b.money(AiStrings.tr(hi, "Total owed on $dateText", "$dateText को कुल बकाया"), owedOnDate)
                        balOnDate?.let {
                            b.money(AiStrings.tr(hi, "Principal on $dateText", "$dateText को मूलधन"), it.outstandingPrincipal)
                            b.money(AiStrings.tr(hi, "Interest on $dateText", "$dateText को ब्याज"), it.totalInterest)
                        }
                        if (extra.isPositive) {
                            b.money(AiStrings.tr(hi, "Extra above balance", "बकाया से अधिक राशि"), extra)
                        }
                        if (!hi) {
                            "On $dateText, $name's total balance is ${owedOnDate.formatInr()}, so ${amount.formatInr()} is ${extra.formatInr()} more than needed. Returning ${owedOnDate.formatInr()} on $dateText would pay off the loan in full. Nothing was saved."
                        } else {
                            "$dateText को $name पर कुल बकाया ${owedOnDate.formatInr()} है, इसलिए ${amount.formatInr()} आवश्यक राशि से ${extra.formatInr()} अधिक है। $dateText को ${owedOnDate.formatInr()} लौटाने पर पूरा कर्ज़ चुकता हो जाएगा। कुछ सेव नहीं हुआ।"
                        }
                    }
                    else -> AiStrings.domainError(err, hi)
                }
                answer(AiStrings.tr(hi, "What-if preview for $name", "$name के भुगतान का अनुमान"), summary, b, loanId)
            }
            is DomainResult.Success -> {
                val sim = r.value
                val p = sim.preview
                val beforeTotal = p.outstandingPrincipalBefore + p.outstandingInterestBefore
                val b = Builder()
                b.money(AiStrings.tr(hi, "Owed on $dateText (before)", "$dateText को कुल बकाया (पहले)"), beforeTotal)
                b.money(AiStrings.tr(hi, "Principal before", "पहले मूलधन"), p.outstandingPrincipalBefore)
                b.money(AiStrings.tr(hi, "Accrued interest before", "पहले अर्जित ब्याज"), p.outstandingInterestBefore)
                b.text(AiStrings.tr(hi, "Allocation rule", "भुगतान विभाजन नियम"), AiStrings.allocationPolicyLabel(p.allocationPolicy, hi))
                b.money(AiStrings.tr(hi, "Hypothetical payment ($dateText)", "अनुमानित भुगतान ($dateText)"), p.amount)
                b.money(AiStrings.tr(hi, "Goes to interest", "ब्याज में जाएगा"), p.toInterest)
                b.money(AiStrings.tr(hi, "Goes to principal", "मूलधन में जाएगा"), p.toPrincipal)
                b.money(AiStrings.tr(hi, "Remaining principal", "शेष मूलधन"), p.remainingPrincipal)
                if (!p.remainingInterest.isZero) {
                    b.money(AiStrings.tr(hi, "Remaining interest", "शेष ब्याज"), p.remainingInterest)
                }
                b.money(AiStrings.tr(hi, "Still owed after payment", "भुगतान के बाद बकाया"), p.remainingTotal)

                val oneMonthDateText = sim.balanceAfterOneMonth?.asOfDate?.let { DateFormatter.format(it, hi) }
                val fullBase = principalBasis == InterestPrincipalBasis.FULL_PRINCIPAL && !p.settlesLoan
                val basisText = if (fullBase) {
                    AiStrings.tr(hi, "Full original amount (${detail.loan.principal.formatInr()})", "पूरी मूल राशि (${detail.loan.principal.formatInr()})")
                } else {
                    AiStrings.tr(hi, "Remaining principal (${p.remainingPrincipal.formatInr()})", "बकाया मूलधन (${p.remainingPrincipal.formatInr()})")
                }
                if (!p.settlesLoan && !detail.currentConfiguration.rate.signum().let { it == 0 }) {
                    b.text(AiStrings.tr(hi, "Interest calculated on", "आगे ब्याज की गणना"), basisText)
                    b.allow(detail.loan.principal)
                }
                val interestSaved = if (!fullBase && sim.balanceAfterOneMonth != null && sim.baselineAfterOneMonth != null) {
                    val baseInterestDelta = sim.baselineAfterOneMonth.totalInterest - p.outstandingInterestBefore
                    val afterInterestDelta = sim.balanceAfterOneMonth.totalInterest - p.remainingInterest
                    (baseInterestDelta - afterInterestDelta).takeIf { it.isPositive }
                } else {
                    null
                }
                val projBal = sim.balanceAtProjection
                val baseProj = sim.baselineAtProjection
                val projDateText = projBal?.asOfDate?.let { DateFormatter.format(it, hi) }
                val projInterestEarned = projBal?.let { it.totalInterest + it.interestPaid }
                val projInterestSaved = if (!fullBase && projBal != null && baseProj != null) {
                    ((baseProj.totalInterest + baseProj.interestPaid) - (projBal.totalInterest + projBal.interestPaid))
                        .takeIf { it.isPositive }
                } else {
                    null
                }
                if (projBal != null && projInterestEarned != null) {
                    b.money(AiStrings.tr(hi, "Total interest by $projDateText", "$projDateText तक कुल ब्याज"), projInterestEarned)
                    if (!projBal.totalInterest.isZero) {
                        b.money(AiStrings.tr(hi, "Interest still owed on $projDateText", "$projDateText को बकाया ब्याज"), projBal.totalInterest)
                    }
                    b.money(AiStrings.tr(hi, "Owed on $projDateText", "$projDateText को कुल बकाया"), projBal.totalOutstanding)
                    projInterestSaved?.let {
                        b.money(AiStrings.tr(hi, "Interest saved by $projDateText", "$projDateText तक ब्याज की बचत"), it)
                    }
                } else {
                    sim.balanceAfterOneMonth?.let { nextBal ->
                        b.money(AiStrings.tr(hi, "Owed 1 month later (${oneMonthDateText})", "1 महीने बाद बकाया ($oneMonthDateText)"), nextBal.totalOutstanding)
                        b.allow(nextBal.totalInterest)
                    }
                    interestSaved?.let { b.money(AiStrings.tr(hi, "Interest saved next month", "अगले महीने ब्याज की बचत"), it) }
                }
                sim.balanceAtMaturity?.let { matBal ->
                    val matDateText = DateFormatter.format(matBal.asOfDate, hi)
                    b.money(AiStrings.tr(hi, "Owed on due date ($matDateText)", "अंतिम तिथि ($matDateText) पर बकाया"), matBal.totalOutstanding)
                }

                val summary = if (!hi) {
                    buildString {
                        append("What-if preview (nothing saved): if $name returns ${p.amount.formatInr()} on $dateText, ")
                        if (p.settlesLoan) {
                            append("it pays off the loan in full (${p.toInterest.formatInr()} to interest + ${p.toPrincipal.formatInr()} to principal, leaving ₹0.00).")
                        } else {
                            append("${p.toInterest.formatInr()} goes to interest and ${p.toPrincipal.formatInr()} reduces principal, leaving ${p.remainingTotal.formatInr()} (${p.remainingPrincipal.formatInr()} principal")
                            if (!p.remainingInterest.isZero) append(" + ${p.remainingInterest.formatInr()} interest")
                            append(").")
                            if (fullBase) {
                                append(" With ongoing interest on the full ${detail.loan.principal.formatInr()},")
                            }
                            if (projBal != null && projInterestEarned != null) {
                                append(if (fullBase) " by $projDateText" else " By $projDateText")
                                append(", total interest would be ${projInterestEarned.formatInr()} (${p.toInterest.formatInr()} paid + ${projBal.totalInterest.formatInr()} still owed) and total owed ${projBal.totalOutstanding.formatInr()}")
                                if (!fullBase) projInterestSaved?.let { append(" (saving ${it.formatInr()} in interest)") }
                                append(".")
                            } else {
                                sim.balanceAfterOneMonth?.let { nb ->
                                    append(if (fullBase) " 1 month later ($oneMonthDateText), total owed would be ${nb.totalOutstanding.formatInr()}." else " One month later ($oneMonthDateText), total owed would be ${nb.totalOutstanding.formatInr()}")
                                    if (!fullBase) {
                                        interestSaved?.let { append(" (saving ${it.formatInr()} in interest that month)") }
                                        append(".")
                                    }
                                }
                            }
                        }
                    }
                } else {
                    buildString {
                        append("अनुमान (कुछ सेव नहीं हुआ): यदि $name $dateText को ${p.amount.formatInr()} लौटाते हैं, तो ")
                        if (p.settlesLoan) {
                            append("पूरा कर्ज़ चुकता हो जाएगा (${p.toInterest.formatInr()} ब्याज में + ${p.toPrincipal.formatInr()} मूलधन में, बकाया ₹0.00)।")
                        } else {
                            append("${p.toInterest.formatInr()} ब्याज में जाएगा और ${p.toPrincipal.formatInr()} से मूलधन घटेगा, और ${p.remainingTotal.formatInr()} बकाया रहेगा (मूलधन ${p.remainingPrincipal.formatInr()}")
                            if (!p.remainingInterest.isZero) append(" + ब्याज ${p.remainingInterest.formatInr()}")
                            append(")।")
                            if (fullBase) {
                                append(" पूरी ${detail.loan.principal.formatInr()} राशि पर ब्याज जारी रखने से,")
                            }
                            if (projBal != null && projInterestEarned != null) {
                                append(" $projDateText तक कुल ब्याज ${projInterestEarned.formatInr()} बनेगा (${p.toInterest.formatInr()} प्राप्त + ${projBal.totalInterest.formatInr()} बकाया) और कुल बकाया ${projBal.totalOutstanding.formatInr()} होगा")
                                if (!fullBase) projInterestSaved?.let { append(" (${it.formatInr()} ब्याज की बचत)") }
                                append("।")
                            } else {
                                sim.balanceAfterOneMonth?.let { nb ->
                                    append(" 1 महीने बाद ($oneMonthDateText) कुल बकाया ${nb.totalOutstanding.formatInr()} होगा")
                                    if (!fullBase) interestSaved?.let { append(" (उस महीने ${it.formatInr()} ब्याज की बचत)") }
                                    append("।")
                                }
                            }
                        }
                    }
                }
                answer(
                    AiStrings.tr(hi, "What-if preview for $name ($dateText)", "$name के भुगतान का अनुमान ($dateText)"),
                    summary,
                    b,
                    loanId,
                    extraFacts = "Simulation only on ${DateFormatter.format(repaymentDate)} assuming no other payments.",
                )
            }
        }
    }
}
