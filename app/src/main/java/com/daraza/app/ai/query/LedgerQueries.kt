package com.daraza.app.ai.query

import com.daraza.app.ai.AiStrings
import com.daraza.app.ai.action.LedgerGateway
import com.daraza.app.ai.intent.TimePeriod
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.model.BorrowerSummary
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanSummary
import com.daraza.app.domain.model.LoanType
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
    data class Outstanding(val borrowerId: String?, val asOfDate: LocalDate? = null) : LedgerQuery
    data object TopBorrowers : LedgerQuery
    data object ActiveBorrowerCount : LedgerQuery
    data class BorrowerDetails(val borrowerId: String) : LedgerQuery
    data class LoanDetails(val borrowerId: String) : LedgerQuery
    data object Overdue : LedgerQuery
    data class Interest(val period: TimePeriod, val borrowerId: String? = null, val asOfDate: LocalDate? = null) : LedgerQuery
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

    suspend fun answer(query: LedgerQuery): QueryAnswer {
        val hi = isHindi()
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
                b.text(AiStrings.tr(hi, "Open loans", "सक्रिय लोन"), s.openLoans.toString())
                answer(
                    AiStrings.tr(hi, "Total lent", "कुल दिया गया पैसा"),
                    if (!s.hasAnyLoans) AiStrings.tr(hi, "You haven't recorded any loans yet.", "आपने अभी तक कोई लोन दर्ज नहीं किया है।")
                    else AiStrings.tr(
                        hi,
                        "You have lent ${s.totalLent.formatInr()} in total. ${s.totalRepaymentsReceived.formatInr()} has come back, and ${s.totalOutstanding.formatInr()} is still owed to you.",
                        "आपने कुल ${s.totalLent.formatInr()} उधार दिए हैं। ${s.totalRepaymentsReceived.formatInr()} वापस आ चुके हैं और ${s.totalOutstanding.formatInr()} अभी भी बकाया हैं।",
                    ),
                    b,
                )
            }

            is LedgerQuery.Outstanding -> outstanding(view, query.borrowerId, query.asOfDate, hi)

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
                b.text(AiStrings.tr(hi, "Borrowers with open loans", "सक्रिय लोन वाले उधारकर्ता"), withOpen.toString())
                b.text(AiStrings.tr(hi, "All active borrowers", "कुल सक्रिय उधारकर्ता"), active.size.toString())
                b.text(AiStrings.tr(hi, "Open loans", "सक्रिय लोन"), s.openLoans.toString())
                answer(
                    AiStrings.tr(hi, "Active borrowers", "सक्रिय उधारकर्ता"),
                    AiStrings.tr(
                        hi,
                        "You have $withOpen borrower${if (withOpen == 1) "" else "s"} with open loans, out of ${active.size} in your ledger.",
                        "आपके खाते में कुल ${active.size} में से $withOpen उधारकर्ताओं के लोन अभी सक्रिय हैं।",
                    ),
                    b,
                )
            }

            is LedgerQuery.BorrowerDetails -> {
                val bs = borrower(query.borrowerId) ?: return notFound(hi)
                val b = Builder()
                b.text(AiStrings.tr(hi, "Loans", "लोन"), bs.loans.count { it.status.countsInTotals }.toString())
                b.text(AiStrings.tr(hi, "Open loans", "सक्रिय लोन"), bs.openLoanCount.toString())
                b.money(AiStrings.tr(hi, "Total lent", "कुल दिया गया"), bs.totalLent)
                b.money(AiStrings.tr(hi, "Total repaid", "कुल चुकाया गया"), bs.totalRepaid)
                b.money(AiStrings.tr(hi, "Owed now", "अभी बकाया"), bs.totalOutstanding)
                if (bs.hasOverdue) b.text(AiStrings.tr(hi, "Overdue", "अतिदेय"), AiStrings.tr(hi, "Yes", "हाँ"))
                answer(
                    "${bs.borrower.name}",
                    AiStrings.tr(
                        hi,
                        "${bs.borrower.name} has ${bs.openLoanCount} open loan${if (bs.openLoanCount == 1) "" else "s"}. You lent ${bs.totalLent.formatInr()}, they repaid ${bs.totalRepaid.formatInr()}, and ${bs.totalOutstanding.formatInr()} is owed now.",
                        "${bs.borrower.name} के ${bs.openLoanCount} सक्रिय लोन हैं। आपने ${bs.totalLent.formatInr()} दिए, उन्होंने ${bs.totalRepaid.formatInr()} चुकाए और अभी ${bs.totalOutstanding.formatInr()} बकाया हैं।",
                    ),
                    b,
                )
            }

            is LedgerQuery.LoanDetails -> {
                val bs = borrower(query.borrowerId) ?: return notFound(hi)
                val loans = bs.loans.filter { it.status.countsInTotals }.sortedByDescending { it.loan.lendingDate }.take(6)
                val b = Builder()
                loans.forEachIndexed { i, l -> loanLines(b, i + 1, l, hi) }
                answer(
                    AiStrings.tr(hi, "${bs.borrower.name}'s loans", "${bs.borrower.name} के लोन"),
                    if (loans.isEmpty()) AiStrings.tr(hi, "${bs.borrower.name} has no loans yet.", "${bs.borrower.name} का अभी कोई लोन नहीं है।")
                    else AiStrings.tr(
                        hi,
                        "${bs.borrower.name} has ${loans.size} loan${if (loans.size == 1) "" else "s"}; ${bs.totalOutstanding.formatInr()} is owed in total.",
                        "${bs.borrower.name} के ${loans.size} लोन हैं; कुल ${bs.totalOutstanding.formatInr()} बकाया हैं।",
                    ),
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
                    AiStrings.tr(hi, "Overdue loans", "अतिदेय लोन"),
                    if (overdue.isEmpty()) AiStrings.tr(hi, "None of your loans are overdue.", "आपका कोई भी लोन अतिदेय नहीं है।")
                    else AiStrings.tr(
                        hi,
                        "${overdue.size} loan${if (overdue.size == 1) " is" else "s are"} overdue, totalling ${total.formatInr()}.",
                        "${overdue.size} लोन अतिदेय हैं, जिनका कुल बकाया ${total.formatInr()} है।",
                    ),
                    b,
                )
            }

            is LedgerQuery.Interest -> interest(query.period, view, query.borrowerId, query.asOfDate, hi)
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
        val loanPrefix = AiStrings.tr(hi, "Loan $n", "लोन $n")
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

    private suspend fun outstanding(view: com.daraza.app.domain.model.PortfolioView, borrowerId: String?, asOfDate: LocalDate?, hi: Boolean): QueryAnswer {
        val today = ledger.today
        val bs = borrowerId?.let { id -> view.borrowers.firstOrNull { it.borrower.id == id } ?: return notFound(hi) }
        val targetDate = asOfDate ?: today
        if (!targetDate.isAfter(today)) {
            val s = view.summary
            return if (bs == null) {
                val open = view.loans.filter { it.status.countsInTotals && it.isOpen }.sortedBy { it.loan.lendingDate }
                val b = Builder()
                b.money(AiStrings.tr(hi, "Total owed to you", "कुल बकाया राशि"), s.totalOutstanding)
                b.money(AiStrings.tr(hi, "Principal", "मूलधन"), s.principalOutstanding)
                b.money(AiStrings.tr(hi, "Interest", "ब्याज"), s.interestOwed)
                b.text(AiStrings.tr(hi, "Open loans", "सक्रिय लोन"), s.openLoans.toString())
                if (open.size in 2..6) {
                    open.forEach { l ->
                        val label = AiStrings.tr(
                            hi,
                            "${l.borrowerName} (lent ${DateFormatter.format(l.loan.lendingDate)})",
                            "${l.borrowerName} (${DateFormatter.format(l.loan.lendingDate, true)})",
                        )
                        b.money(label, l.outstanding)
                    }
                }
                answer(
                    AiStrings.tr(hi, "Amount owed to you", "बकाया राशि"),
                    if (s.openLoans == 0) AiStrings.tr(hi, "Nobody owes you anything right now.", "अभी किसी पर कोई पैसा बकाया नहीं है।")
                    else AiStrings.tr(
                        hi,
                        "In total, ${s.totalOutstanding.formatInr()} is owed to you across ${s.openLoans} open loan${if (s.openLoans == 1) "" else "s"}, including ${s.interestOwed.formatInr()} of interest.",
                        "${s.openLoans} सक्रिय लोन में कुल ${s.totalOutstanding.formatInr()} बकाया हैं, जिसमें ${s.interestOwed.formatInr()} ब्याज शामिल है।",
                    ),
                    b,
                    extraFacts = "Calculation date: As of ${DateFormatter.format(today)} (today).",
                )
            } else {
                val open = bs.loans.filter { it.isOpen }
                val b = Builder()
                b.money(AiStrings.tr(hi, "Owed by ${bs.borrower.name}", "${bs.borrower.name} पर कुल बकाया"), bs.totalOutstanding)
                open.take(6).forEachIndexed { i, l ->
                    l.balance?.let { bal ->
                        b.money(
                            AiStrings.tr(
                                hi,
                                "Loan ${i + 1} (lent ${DateFormatter.format(l.loan.lendingDate)}): principal left",
                                "लोन ${i + 1} (${DateFormatter.format(l.loan.lendingDate, true)}): शेष मूलधन",
                            ),
                            bal.outstandingPrincipal,
                        )
                        b.money(AiStrings.tr(hi, "Loan ${i + 1}: interest", "लोन ${i + 1}: ब्याज"), bal.totalInterest)
                    }
                }
                answer(
                    AiStrings.tr(hi, "Amount owed by ${bs.borrower.name}", "${bs.borrower.name} पर बकाया"),
                    if (open.isEmpty()) AiStrings.tr(hi, "${bs.borrower.name} has no open loans.", "${bs.borrower.name} का कोई सक्रिय लोन नहीं है।")
                    else AiStrings.tr(
                        hi,
                        "${bs.borrower.name} currently owes you ${bs.totalOutstanding.formatInr()}, including the calculated interest.",
                        "${bs.borrower.name} पर ब्याज सहित अभी कुल ${bs.totalOutstanding.formatInr()} बकाया हैं।",
                    ),
                    b,
                    extraFacts = "Calculation date: As of ${DateFormatter.format(today)} (today).",
                )
            }
        }

        val open = (bs?.loans ?: view.loans).filter { it.status.countsInTotals && it.isOpen }.sortedBy { it.loan.lendingDate }
        val dateText = DateFormatter.format(targetDate, hi)
        val b = Builder()
        if (open.isEmpty()) {
            val emptySummary = if (bs == null) {
                AiStrings.tr(hi, "You have no open loans, so nobody will owe you anything on $dateText.", "कोई सक्रिय लोन नहीं है, इसलिए $dateText को कोई बकाया नहीं होगा।")
            } else {
                AiStrings.tr(hi, "${bs.borrower.name} has no open loans.", "${bs.borrower.name} का कोई सक्रिय लोन नहीं है।")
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
        b.text(AiStrings.tr(hi, "Open loans", "सक्रिय लोन"), open.size.toString())
        if (anyFixedMaturedBeforeTarget) {
            b.money(AiStrings.tr(hi, "If fixed loan(s) paid on due date", "नियत लोन देय तिथि पर चुकने पर"), totalIfFixedPaidAtMaturity)
        }
        items.take(6).forEachIndexed { idx, item ->
            val l = item.summary
            val prefix = if (bs == null) {
                AiStrings.tr(hi, "${l.borrowerName} (lent ${DateFormatter.format(l.loan.lendingDate)})", "${l.borrowerName} (${DateFormatter.format(l.loan.lendingDate, true)})")
            } else {
                AiStrings.tr(hi, "Loan ${idx + 1} (lent ${DateFormatter.format(l.loan.lendingDate)})", "लोन ${idx + 1} (${DateFormatter.format(l.loan.lendingDate, true)})")
            }
            b.money(AiStrings.tr(hi, "$prefix on $dateText", "$prefix ($dateText को)"), item.atTarget.totalOutstanding)
            item.atMaturity?.let { mb ->
                b.allow(mb.totalOutstanding)
                b.text(
                    AiStrings.tr(hi, "$prefix fixed term", "$prefix (नियत अवधि)"),
                    AiStrings.tr(hi, "Due ${DateFormatter.format(l.loan.maturityDate!!)}: ${mb.totalOutstanding.formatInr()} by due date", "देय तिथि ${DateFormatter.format(l.loan.maturityDate!!, true)}: ${mb.totalOutstanding.formatInr()}"),
                )
            }
        }
        val summaryText = if (!hi) {
            val whoSuffix = bs?.let { " from ${it.borrower.name}" }.orEmpty()
            val maturityNote = if (anyFixedMaturedBeforeTarget) " If fixed-term loan(s) are repaid on their due date, the total is ${totalIfFixedPaidAtMaturity.formatInr()}." else ""
            "By $dateText, ${totalOwed.formatInr()} is projected$whoSuffix across ${open.size} open loan${if (open.size == 1) "" else "s"} (${totalPrincipal.formatInr()} principal + ${totalInterest.formatInr()} interest, assuming no repayments before then).$maturityNote"
        } else {
            val whoSuffix = bs?.let { " ${it.borrower.name} से" }.orEmpty()
            val maturityNote = if (anyFixedMaturedBeforeTarget) " यदि नियत अवधि वाला लोन देय तिथि पर चुकाया जाता है, तो कुल राशि ${totalIfFixedPaidAtMaturity.formatInr()} होगी।" else ""
            "$dateText तक$whoSuffix ${open.size} सक्रिय लोन से कुल ${totalOwed.formatInr()} अनुमानित हैं (मूलधन ${totalPrincipal.formatInr()} + ब्याज ${totalInterest.formatInr()}, यदि बीच में कोई भुगतान न हो)।$maturityNote"
        }
        val title = if (bs == null) {
            AiStrings.tr(hi, "Projected total on $dateText", "$dateText को अनुमानित कुल")
        } else {
            AiStrings.tr(hi, "Projected for ${bs.borrower.name} on $dateText", "$dateText को ${bs.borrower.name} का अनुमानित बकाया")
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

    private suspend fun interest(period: TimePeriod, view: com.daraza.app.domain.model.PortfolioView, borrowerId: String?, asOfDate: LocalDate?, hi: Boolean): QueryAnswer {
        val bs = borrowerId?.let { id -> view.borrowers.firstOrNull { it.borrower.id == id } ?: return notFound(hi) }
        val counted = (bs?.loans ?: view.loans).filter { it.status.countsInTotals }
        val b = Builder()
        val today = ledger.today
        if (asOfDate != null && asOfDate.isAfter(today)) {
            val dateText = DateFormatter.format(asOfDate, hi)
            val whoPrefix = bs?.let { "${it.borrower.name}: " }.orEmpty()
            if (counted.isEmpty()) {
                return answer(
                    AiStrings.tr(hi, "Projected interest by $dateText", "$dateText तक अनुमानित ब्याज"),
                    if (bs == null) AiStrings.tr(hi, "You haven't recorded any loans yet.", "आपने अभी तक कोई लोन दर्ज नहीं किया है।")
                    else AiStrings.tr(hi, "${bs.borrower.name} has no loans yet.", "${bs.borrower.name} का अभी कोई लोन नहीं है।"),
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
                b.money(AiStrings.tr(hi, "If fixed loan(s) paid on due date", "नियत लोन देय तिथि पर चुकने पर"), totalIfFixedPaidAtMaturity)
            }
            if (rows.size <= 6) {
                rows.filter { it.loan.isOpen || !it.earned.isZero }.forEachIndexed { idx, item ->
                    val l = item.loan
                    val label = if (bs == null) "${l.borrowerName} (${l.loan.principal.formatInr()})" else "${AiStrings.tr(hi, "Loan ${idx + 1}", "लोन ${idx + 1}")} (${l.loan.principal.formatInr()})"
                    b.money(AiStrings.tr(hi, "$label: interest by $dateText", "$label: $dateText तक ब्याज"), item.earned)
                    item.atMaturityEarned?.let { me ->
                        b.allow(me)
                        b.text(
                            AiStrings.tr(hi, "$label fixed term", "$label (नियत अवधि)"),
                            AiStrings.tr(hi, "Due ${DateFormatter.format(l.loan.maturityDate!!)}: ${me.formatInr()} by due date", "देय तिथि ${DateFormatter.format(l.loan.maturityDate!!, true)}: ${me.formatInr()}"),
                        )
                    }
                }
            }
            val summary = if (!hi) {
                val whoText = bs?.let { " from ${it.borrower.name}" }.orEmpty()
                val maturityNote = if (anyFixedMaturedBeforeTarget) " If fixed-term loan(s) close on their due date, total interest is ${totalIfFixedPaidAtMaturity.formatInr()}." else ""
                "By $dateText, you will earn ${totalEarned.formatInr()} in interest$whoText (${totalReceived.formatInr()} received so far, ${totalOwed.formatInr()} still owed on $dateText, assuming no repayments before then).$maturityNote"
            } else {
                val whoText = bs?.let { " (${it.borrower.name})" }.orEmpty()
                val maturityNote = if (anyFixedMaturedBeforeTarget) " यदि नियत अवधि वाला लोन देय तिथि पर बंद हो जाता है, तो कुल ब्याज ${totalIfFixedPaidAtMaturity.formatInr()} होगा।" else ""
                "$dateText तक$whoText कुल ${totalEarned.formatInr()} ब्याज बनेगा (अब तक ${totalReceived.formatInr()} प्राप्त, $dateText को ${totalOwed.formatInr()} बकाया, यदि बीच में कोई भुगतान न हो)।$maturityNote"
            }
            return answer(
                AiStrings.tr(hi, "Projected interest by $dateText", "$dateText तक अनुमानित ब्याज"),
                summary,
                b,
                extraFacts = "Calculation date: Projected through ${DateFormatter.format(asOfDate)} assuming no further repayments before then.",
            )
        }

        val title = bs?.let { "${it.borrower.name}: ${periodTitle(period, hi)}" } ?: periodTitle(period, hi)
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
            val whoText = bs?.let { " for ${it.borrower.name}" }.orEmpty()
            if (counted.isEmpty()) "You haven't recorded any loans yet." else "Interest $label$whoText: ${accrued.formatInr()} has accrued and ${received.formatInr()} has actually been received. ${owed.formatInr()} of interest is still owed to you."
        } else {
            val label = when (period) { TimePeriod.ALL_TIME -> "अब तक"; TimePeriod.TODAY -> "आज"; TimePeriod.THIS_MONTH -> "इस माह"; TimePeriod.LAST_MONTH -> "पिछले माह"; TimePeriod.THIS_YEAR -> "इस वर्ष" }
            val whoText = bs?.let { " (${it.borrower.name})" }.orEmpty()
            if (counted.isEmpty()) "आपने अभी तक कोई लोन दर्ज नहीं किया है।" else "$label$whoText: ${accrued.formatInr()} ब्याज जुड़ा है और ${received.formatInr()} प्राप्त हुआ है। ${owed.formatInr()} ब्याज अभी भी बकाया है।"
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
        b.text(AiStrings.tr(hi, "New loans", "नए लोन"), lent.size.toString())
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
                "$name में आपने ${lent.size} नए लोन में ${lentTotal.formatInr()} उधार दिए और भुगतान में ${received.formatInr()} प्राप्त हुए। इस दौरान ${accrued.formatInr()} ब्याज जुड़ा।",
            ),
            b,
        )
    }

    // ------------------------------------------------------------------ explanation of one loan's interest

    private suspend fun explain(loanId: String, hi: Boolean): QueryAnswer {
        val d = ledger.loanDetail(loanId) ?: return notFound(hi)
        val bal = d.balance ?: return QueryAnswer(
            AiStrings.tr(hi, "Interest", "ब्याज"),
            AiStrings.tr(hi, "I couldn't calculate this loan right now.", "इस लोन की गणना अभी नहीं हो सकी।"),
            emptyList(),
            "The calculation failed.",
            emptySet(),
            loanId,
        )
        val c = d.currentConfiguration
        val b = Builder()
        b.money(AiStrings.tr(hi, "Amount lent", "दी गई राशि"), d.loan.principal)
        b.text(AiStrings.tr(hi, "Lent on", "लोन देने की तारीख"), DateFormatter.format(d.loan.lendingDate, hi))
        b.text(AiStrings.tr(hi, "Days since lending", "लोन दिए हुए दिन"), d.daysElapsed.toString())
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
            "$name के ${d.loan.principal.formatInr()} के लोन (तारीख ${DateFormatter.format(d.loan.lendingDate, true)}) पर $rateText से " +
                (if (c.calculationType.name == "SIMPLE") "साधारण ब्याज" else "चक्रवृद्धि ब्याज") +
                " लगता है। ${d.daysElapsed} दिनों के बाद ${bal.totalInterest.formatInr()} ब्याज बकाया है और ${bal.interestPaid.formatInr()} ब्याज चुकाया जा चुका है। अभी कुल ${bal.totalOutstanding.formatInr()} बकाया हैं।"
        }
        return answer(AiStrings.tr(hi, "How $name's interest works", "$name के लोन के ब्याज का विवरण"), summary, b, loanId)
    }
}
