package com.daraza.app.ai.action

import com.daraza.app.ai.intent.Entities
import com.daraza.app.ai.intent.Interpretation
import com.daraza.app.ai.intent.IntentType
import com.daraza.app.ai.intent.QueryFocus
import com.daraza.app.ai.intent.TimePeriod
import com.daraza.app.ai.query.LedgerQuery
import com.daraza.app.ai.query.rateLabel
import com.daraza.app.domain.IdGenerator
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.finance.LoanEstimator
import com.daraza.app.domain.model.BorrowerSummary
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanSummary
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.NewBorrower
import com.daraza.app.domain.model.NewRepayment
import com.daraza.app.domain.model.PaymentMethod
import com.daraza.app.domain.model.isOpen
import com.daraza.app.domain.validation.BorrowerValidator
import com.daraza.app.domain.validation.InterestConfigurationValidator
import com.daraza.app.domain.validation.LoanValidator
import com.daraza.app.util.DateFormatter
import com.daraza.app.util.formatInr
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth

/** One option in a "which one did you mean?" question. Picking it re-runs validation locally; no model call is involved. */
data class Choice(val label: String, val interpretation: Interpretation)

/** What Daraza decided to do with an [Interpretation] after checking it against the real ledger. */
sealed interface Understanding {
    data class Propose(val action: ProposedAction) : Understanding
    data class Query(val query: LedgerQuery) : Understanding
    data class Clarify(val question: String, val choices: List<Choice> = emptyList()) : Understanding
    data class Reply(val text: String) : Understanding
    data class Reject(val text: String) : Understanding
}

/**
 * The gate between what Gemini SAID and what Daraza will DO. It trusts nothing in the interpretation: every amount, rate,
 * date and name is re-checked, missing details are re-derived locally (never taken from the model's `missing_fields`), people
 * are matched against the real borrower list, and ambiguity always becomes a question, never a guess. It produces proposals
 * and answers; it can write nothing.
 */
class IntentValidator(private val ledger: LedgerGateway, private val ids: IdGenerator = IdGenerator.Uuid) {

    suspend fun validate(i: Interpretation): Understanding {
        val e = i.entities
        if ("currency" in e.invalidFields) return Understanding.Reject("Daraza keeps records in Indian rupees (₹) only.")
        return when (i.intent) {
            IntentType.GENERAL_QUESTION, IntentType.UNKNOWN_INTENT ->
                Understanding.Reply(i.reply ?: "I can help with your lending records: adding borrowers, recording loans and repayments, and answering questions about balances and interest.")
            IntentType.CLARIFICATION_REQUIRED ->
                Understanding.Clarify(i.clarificationQuestion ?: "Could you tell me a little more about what you'd like to do?")
            IntentType.ADD_BORROWER -> addBorrower(i)
            IntentType.CREATE_LOAN -> createLoan(i)
            IntentType.RECORD_REPAYMENT -> recordRepayment(i)
            IntentType.GET_TOTAL_LENT -> Understanding.Query(LedgerQuery.TotalLent)
            IntentType.GET_OVERDUE_LOANS -> Understanding.Query(LedgerQuery.Overdue)
            IntentType.GET_OUTSTANDING_BALANCE -> when {
                e.borrowerName != null || i.resolvedBorrowerId != null -> withBorrower(i, mutating = false) { Understanding.Query(LedgerQuery.Outstanding(it.borrower.id)) }
                e.focus == QueryFocus.TOP_BORROWER -> Understanding.Query(LedgerQuery.TopBorrowers)
                else -> Understanding.Query(LedgerQuery.Outstanding(null))
            }
            IntentType.GET_BORROWER_DETAILS -> when {
                e.borrowerName != null || i.resolvedBorrowerId != null -> withBorrower(i, mutating = false) { Understanding.Query(LedgerQuery.BorrowerDetails(it.borrower.id)) }
                e.focus == QueryFocus.ACTIVE_BORROWER_COUNT -> Understanding.Query(LedgerQuery.ActiveBorrowerCount)
                else -> ask(i, "borrower_name", "Which borrower would you like to know about?")
            }
            IntentType.GET_LOAN_DETAILS -> needsBorrower(i) { Understanding.Query(LedgerQuery.LoanDetails(it.borrower.id)) }
            IntentType.GET_REPAYMENT_HISTORY -> needsBorrower(i) { Understanding.Query(LedgerQuery.RepaymentHistory(it.borrower.id)) }
            IntentType.GET_INTEREST_SUMMARY -> Understanding.Query(LedgerQuery.Interest(e.timePeriod ?: TimePeriod.ALL_TIME))
            IntentType.GET_MONTHLY_SUMMARY -> {
                val month = e.month?.let { runCatching { YearMonth.parse(it) }.getOrNull() }
                    ?: when (e.timePeriod) { TimePeriod.LAST_MONTH -> YearMonth.from(ledger.today).minusMonths(1); else -> YearMonth.from(ledger.today) }
                Understanding.Query(LedgerQuery.Monthly(month))
            }
            IntentType.EXPLAIN_INTEREST -> needsBorrower(i) { bs -> chooseLoan(i, bs, open = false) { Understanding.Query(LedgerQuery.ExplainInterest(it.loan.id)) } }
        }
    }

    // ------------------------------------------------------------------ add borrower

    private suspend fun addBorrower(i: Interpretation): Understanding {
        val name = i.entities.borrowerName ?: return ask(i, "borrower_name", "What is the borrower's name?")
        val valid = BorrowerValidator.validate(NewBorrower(name, i.entities.phoneNumber))
        val clean = (valid as? DomainResult.Success)?.value ?: return Understanding.Reject((valid as DomainResult.Failure).error.message)
        val existing = ledger.portfolio().borrowers.filter { !it.borrower.isArchived && NameMatcher.normalize(it.borrower.name) == NameMatcher.normalize(clean.name) }
        val rows = listOf(CardRow("Name", clean.name, true)) + listOfNotNull(clean.phoneNumber?.let { CardRow("Phone", it) })
        val notes = if (existing.isEmpty()) emptyList() else listOf("You already have ${existing.size} borrower${if (existing.size == 1) "" else "s"} named ${clean.name}. This will add another person with the same name.")
        return Understanding.Propose(AddBorrowerAction(ids.newId(), clean.name, clean.phoneNumber, ConfirmationCard("Add this borrower?", rows, notes)))
    }

    // ------------------------------------------------------------------ create loan

    private suspend fun createLoan(i: Interpretation): Understanding {
        val e = i.entities
        val resolved = resolveBorrower(i, mutating = true, allowNew = true)
        if (resolved is Resolution.Stop) return resolved.understanding
        val borrowerId: String?; val borrowerName: String; val newName: String?
        when (resolved) {
            is Resolution.Existing -> { borrowerId = resolved.summary.borrower.id; borrowerName = resolved.summary.borrower.name; newName = null }
            is Resolution.New -> { borrowerId = null; borrowerName = resolved.name; newName = resolved.name }
            is Resolution.Stop -> error("unreachable")
        }
        val who = borrowerName
        val principal = e.principalPaise
        if ("principal" in e.invalidFields || principal == null) return ask(i, "principal", "How much money would you like to lend $who?")
        if (principal <= 0 || principal > LoanValidator.MAX_PRINCIPAL_PAISE) return Understanding.Reject("That loan amount isn't valid. Please give an amount greater than zero.")
        if ("interest_rate" in e.invalidFields || e.rate == null) return ask(i, "interest_rate", "What interest rate should I use for $who's loan? You can say 0 for no interest.")
        val rate = BigDecimal(e.rate)
        val period = e.ratePeriod
        if (rate.signum() > 0 && period == null) return ask(i, "interest_period", "Is that ${e.rate}% per month, per year, per week or per day?")
        val ratePeriod = period ?: InterestRatePeriod.MONTHLY
        if (ratePeriod == InterestRatePeriod.CUSTOM && e.customPeriodDays == null) return ask(i, "custom_period_days", "Every how many days does the ${e.rate}% apply?")
        val calc = e.interestType ?: InterestCalculationType.SIMPLE
        var compounding = CompoundingFrequency.NONE
        if (calc == InterestCalculationType.COMPOUND) {
            compounding = e.compounding ?: return ask(i, "compounding", "How often should the interest be added to the balance: monthly, quarterly or yearly?")
        }
        val today = ledger.today
        val lending = e.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: today
        if (lending.isAfter(today)) return Understanding.Reject("The lending date can't be in the future (${DateFormatter.format(lending)}).")
        val maturity = e.maturityDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        if (maturity != null && !maturity.isAfter(lending)) return Understanding.Reject("The due date must be after the lending date.")
        val loanType = if (maturity != null) LoanType.FIXED_TERM else LoanType.OPEN_ENDED

        val config = InterestConfiguration(
            id = "draft", calculationType = calc, rate = rate, ratePeriod = ratePeriod,
            customPeriodDays = if (ratePeriod == InterestRatePeriod.CUSTOM) e.customPeriodDays else null,
            dayCountConvention = InterestConfiguration.defaultDayCountFor(ratePeriod),
            compoundingFrequency = compounding, effectiveDate = lending, createdAt = Instant.EPOCH,
        )
        (InterestConfigurationValidator.validate(config) as? DomainResult.Failure)?.let { return Understanding.Reject(it.error.message) }

        val money = Money.ofPaise(principal)
        val rows = mutableListOf(
            CardRow("Borrower", if (newName != null) "$borrowerName (new)" else borrowerName, true),
            CardRow("Amount lent", money.formatInr(), true),
            CardRow("Interest", rateLabel(rate, ratePeriod, config.customPeriodDays) + if (calc == InterestCalculationType.COMPOUND) ", compounded ${compounding.name.lowercase().replace('_', ' ')}" else ", simple"),
            CardRow("Lending date", DateFormatter.format(lending)),
            CardRow("Repayment due", maturity?.let { DateFormatter.format(it) } ?: "No fixed date"),
        )
        val notes = mutableListOf<String>()
        if (newName != null) notes += "I couldn't find \"$newName\" in your ledger, so confirming will add them as a new borrower."
        // The estimate is produced by the real engine on a throw-away loan: nothing is stored.
        (LoanEstimator.estimate(money, lending, loanType, maturity, config) as? DomainResult.Success)?.value?.forEach { p ->
            rows += CardRow(if (loanType == LoanType.FIXED_TERM) "Owed at due date (if unpaid)" else "Owed on ${DateFormatter.format(p.date)} (if unpaid)", p.totalOutstanding.formatInr())
        }
        val action = CreateLoanAction(
            id = ids.newId(), borrowerId = borrowerId, newBorrowerName = newName, borrowerName = borrowerName, principalPaise = principal,
            lendingDate = lending.toString(), rate = rate.stripTrailingZeros().toPlainString(), ratePeriod = ratePeriod, customPeriodDays = config.customPeriodDays,
            calculationType = calc, compounding = compounding, loanType = loanType, maturityDate = maturity?.toString(),
            card = ConfirmationCard("Create this loan?", rows, notes),
        )
        return Understanding.Propose(action)
    }

    // ------------------------------------------------------------------ repayment

    private suspend fun recordRepayment(i: Interpretation): Understanding {
        val e = i.entities
        return withBorrower(i, mutating = true) { bs ->
            val amount = e.amountPaise
            if ("amount" in e.invalidFields || amount == null) return@withBorrower ask(i, "amount", "How much did ${bs.borrower.name} pay?")
            if (amount <= 0) return@withBorrower Understanding.Reject("A repayment must be more than zero.")
            chooseLoan(i, bs, open = true) { loan ->
                val today = ledger.today
                val date = e.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: today
                if (date.isAfter(today)) return@chooseLoan Understanding.Reject("A repayment can't be dated in the future (${DateFormatter.format(date)}).")
                val id = ids.newId()
                when (val p = ledger.preview(NewRepayment(loan.loan.id, Money.ofPaise(amount), date, PaymentMethod.CASH, id = id))) {
                    is DomainResult.Failure -> Understanding.Reject(
                        when (val err = p.error) {
                            is com.daraza.app.domain.error.DomainError.RepaymentExceedsBalance ->
                                "${Money.ofPaise(amount).formatInr()} is more than the ${Money.ofPaise(err.outstandingInPaise).formatInr()} ${bs.borrower.name} owes on that loan."
                            else -> err.message
                        },
                    )
                    is DomainResult.Success -> {
                        val v = p.value
                        val rows = listOf(
                            CardRow("Borrower", bs.borrower.name, true),
                            CardRow("Loan", "${loan.loan.principal.formatInr()} lent on ${DateFormatter.format(loan.loan.lendingDate)}"),
                            CardRow("Payment received", v.amount.formatInr(), true),
                            CardRow("Date", DateFormatter.format(v.repaymentDate)),
                            CardRow("Goes to interest", v.toInterest.formatInr()),
                            CardRow("Goes to principal", v.toPrincipal.formatInr()),
                            CardRow("Still owed afterwards", v.remainingTotal.formatInr(), true),
                        )
                        val notes = if (v.settlesLoan) listOf("This pays the loan off in full.") else emptyList()
                        Understanding.Propose(RecordRepaymentAction(id, loan.loan.id, bs.borrower.name, amount, date.toString(), ConfirmationCard("Record this repayment?", rows, notes)))
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ loan and borrower resolution

    private suspend fun chooseLoan(i: Interpretation, bs: BorrowerSummary, open: Boolean, onLoan: suspend (LoanSummary) -> Understanding): Understanding {
        val loans = bs.loans.filter { if (open) it.isOpen else it.status.countsInTotalsPublic() }
        i.resolvedLoanId?.let { id -> loans.firstOrNull { it.loan.id == id }?.let { return onLoan(it) } }
        return when {
            loans.isEmpty() -> Understanding.Reject(if (open) "${bs.borrower.name} has no open loans, so there is nothing to repay." else "${bs.borrower.name} has no loans yet.")
            loans.size == 1 -> onLoan(loans[0])
            else -> Understanding.Clarify(
                "${bs.borrower.name} has ${loans.size} ${if (open) "open " else ""}loans. Which one do you mean?",
                loans.sortedBy { it.loan.lendingDate }.map { l ->
                    Choice("${l.loan.principal.formatInr()} lent ${DateFormatter.format(l.loan.lendingDate)} · owes ${l.outstanding.formatInr()}", i.copy(resolvedBorrowerId = bs.borrower.id, resolvedLoanId = l.loan.id))
                },
            )
        }
    }

    private fun com.daraza.app.domain.model.LoanStatus.countsInTotalsPublic() = this != com.daraza.app.domain.model.LoanStatus.DRAFT && this != com.daraza.app.domain.model.LoanStatus.CANCELLED

    private sealed interface Resolution {
        data class Existing(val summary: BorrowerSummary) : Resolution
        data class New(val name: String) : Resolution
        data class Stop(val understanding: Understanding) : Resolution
    }

    private suspend fun needsBorrower(i: Interpretation, then: suspend (BorrowerSummary) -> Understanding): Understanding =
        if (i.entities.borrowerName == null && i.resolvedBorrowerId == null) ask(i, "borrower_name", "Which borrower do you mean?") else withBorrower(i, mutating = false, then)

    private suspend fun withBorrower(i: Interpretation, mutating: Boolean, then: suspend (BorrowerSummary) -> Understanding): Understanding =
        when (val r = resolveBorrower(i, mutating, allowNew = false)) {
            is Resolution.Existing -> then(r.summary)
            is Resolution.Stop -> r.understanding
            is Resolution.New -> error("unreachable")
        }

    /**
     * Never guesses between people. One exact or one partial match is used (the confirmation card always shows the full name);
     * several matches become a question; only a near-miss spelling becomes a "did you mean" question.
     */
    private suspend fun resolveBorrower(i: Interpretation, mutating: Boolean, allowNew: Boolean): Resolution {
        val borrowers = ledger.portfolio().borrowers.filter { !mutating || !it.borrower.isArchived }
        if (i.resolvedBorrowerId == NEW_BORROWER && allowNew) i.entities.borrowerName?.let { return Resolution.New(it.trim()) }
        i.resolvedBorrowerId?.let { id -> borrowers.firstOrNull { it.borrower.id == id }?.let { return Resolution.Existing(it) } }
        val name = i.entities.borrowerName?.trim()?.takeIf { it.isNotEmpty() }
            ?: return Resolution.Stop(ask(i, "borrower_name", "Who is this for?"))
        val match = NameMatcher.find(name, borrowers.map { it.borrower.id to it.borrower.name })
        val byId = borrowers.associateBy { it.borrower.id }
        fun describe(b: BorrowerSummary): String = buildString {
            append(b.borrower.name)
            b.borrower.phoneNumber?.takeIf { it.length >= 4 }?.let { append(" · …").append(it.takeLast(4)) }
            if (b.openLoanCount > 0) append(" · owes ").append(b.totalOutstanding.formatInr()) else append(" · no open loans")
        }
        return when (match.quality) {
            NameMatcher.Quality.EXACT, NameMatcher.Quality.PARTIAL -> when (match.ids.size) {
                1 -> Resolution.Existing(byId.getValue(match.ids[0]))
                else -> Resolution.Stop(Understanding.Clarify(
                    "You have ${match.ids.size} borrowers matching \"$name\". Which one do you mean?",
                    match.ids.map { id -> Choice(describe(byId.getValue(id)), i.copy(resolvedBorrowerId = id)) },
                ))
            }
            NameMatcher.Quality.FUZZY -> Resolution.Stop(Understanding.Clarify(
                "I couldn't find \"$name\" exactly. Did you mean one of these?",
                match.ids.take(4).map { id -> Choice(describe(byId.getValue(id)), i.copy(resolvedBorrowerId = id)) } +
                    if (allowNew) listOf(Choice("No, add \"$name\" as a new borrower", i.copy(resolvedBorrowerId = NEW_BORROWER))) else emptyList(),
            ))
            NameMatcher.Quality.NONE ->
                if (allowNew) Resolution.New(name)
                else Resolution.Stop(Understanding.Reject("I couldn't find a borrower named \"$name\" in your ledger."))
        }
    }

    /** Prefers the model's own (language-matched) question when it asked about the same missing field; otherwise a local one. */
    private fun ask(i: Interpretation, field: String, fallback: String): Understanding {
        val modelQuestion = i.clarificationQuestion
        val modelAskedThis = i.missingFields.any { it.equals(field, ignoreCase = true) } || (field == "interest_period" && i.missingFields.any { it.contains("period", true) })
        return Understanding.Clarify(if (modelQuestion != null && modelAskedThis && i.missingFields.size <= 1) modelQuestion else fallback)
    }

    companion object {
        /** Sentinel for "the user chose to add a new borrower". */
        const val NEW_BORROWER = "new"
    }
}

/** Rebuilds an interpretation from a proposal so the user can edit a field and have everything re-validated from scratch. */
fun ProposedAction.toInterpretation(): Interpretation = when (this) {
    is AddBorrowerAction -> Interpretation(IntentType.ADD_BORROWER, Entities(borrowerName = name, phoneNumber = phoneNumber))
    is CreateLoanAction -> Interpretation(
        IntentType.CREATE_LOAN,
        Entities(
            borrowerName = borrowerName, principalPaise = principalPaise, rate = rate, ratePeriod = ratePeriod, customPeriodDays = customPeriodDays,
            interestType = calculationType, compounding = compounding.takeIf { it != CompoundingFrequency.NONE }, date = lendingDate, maturityDate = maturityDate,
        ),
        resolvedBorrowerId = borrowerId ?: IntentValidator.NEW_BORROWER,
    )
    is RecordRepaymentAction -> Interpretation(IntentType.RECORD_REPAYMENT, Entities(borrowerName = borrowerName, amountPaise = amountPaise, date = date), resolvedLoanId = loanId)
}

