package com.daraza.app.ai.action

import com.daraza.app.ai.AiStrings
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
import com.daraza.app.domain.model.NewLoan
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
class IntentValidator(
    private val ledger: LedgerGateway,
    private val ids: IdGenerator = IdGenerator.Uuid,
    private val isHindi: suspend () -> Boolean = { false },
) {

    suspend fun validate(i: Interpretation, userText: String = ""): Understanding {
        val hi = isHindi()
        val e = i.entities
        if ("currency" in e.invalidFields) {
            return Understanding.Reject(AiStrings.tr(hi, "Daraza keeps records in Indian rupees (₹) only.", "Daraza केवल भारतीय रुपये (₹) में हिसाब रखता है।"))
        }
        return when (i.intent) {
            IntentType.GENERAL_QUESTION, IntentType.UNKNOWN_INTENT -> Understanding.Reply(
                i.reply ?: AiStrings.tr(
                    hi,
                    "I can help with your lending records: adding borrowers, recording loans and repayments, and answering questions about balances and interest.",
                    "मैं आपके उधार के रिकॉर्ड में मदद कर सकता हूँ: उधारकर्ता जोड़ना, लोन और भुगतान दर्ज करना, और बकाया व ब्याज से जुड़े सवालों के जवाब देना।",
                ),
            )
            IntentType.CLARIFICATION_REQUIRED -> Understanding.Clarify(
                i.clarificationQuestion ?: AiStrings.tr(hi, "Could you tell me a little more about what you'd like to do?", "कृपया थोड़ा और स्पष्ट बताएँ कि आप क्या करना चाहते हैं?"),
            )
            IntentType.ADD_BORROWER -> addBorrower(i, hi)
            IntentType.CREATE_LOAN -> createLoan(i, userText, hi)
            IntentType.EDIT_LOAN -> editLoan(i, hi)
            IntentType.RECORD_REPAYMENT -> recordRepayment(i, hi)
            IntentType.GET_TOTAL_LENT -> {
                val asOf = resolveQueryAsOfDate(i, userText)
                if (asOf != null && asOf.isAfter(ledger.today)) {
                    outstandingQuery(i, userText, asOf, hi)
                } else {
                    Understanding.Query(LedgerQuery.TotalLent)
                }
            }
            IntentType.GET_OVERDUE_LOANS -> Understanding.Query(LedgerQuery.Overdue)
            IntentType.GET_OUTSTANDING_BALANCE -> {
                val effective = stripPortfolioCarryover(i, userText)
                val asOf = resolveQueryAsOfDate(effective, userText)
                when {
                    effective.entities.borrowerName != null || effective.resolvedBorrowerId != null ->
                        withBorrower(effective, mutating = false, hi = hi) { Understanding.Query(LedgerQuery.Outstanding(it.borrower.id, asOf)) }
                    e.focus == QueryFocus.TOP_BORROWER -> Understanding.Query(LedgerQuery.TopBorrowers)
                    else -> Understanding.Query(LedgerQuery.Outstanding(null, asOf))
                }
            }
            IntentType.GET_BORROWER_DETAILS -> when {
                e.borrowerName != null || i.resolvedBorrowerId != null -> withBorrower(i, mutating = false, hi = hi) { Understanding.Query(LedgerQuery.BorrowerDetails(it.borrower.id)) }
                e.focus == QueryFocus.ACTIVE_BORROWER_COUNT -> Understanding.Query(LedgerQuery.ActiveBorrowerCount)
                else -> ask(i, "borrower_name", AiStrings.tr(hi, "Which borrower would you like to know about?", "आप किस उधारकर्ता के बारे में जानना चाहते हैं?"))
            }
            IntentType.GET_LOAN_DETAILS -> needsBorrower(i, hi) { Understanding.Query(LedgerQuery.LoanDetails(it.borrower.id)) }
            IntentType.GET_REPAYMENT_HISTORY -> needsBorrower(i, hi) { Understanding.Query(LedgerQuery.RepaymentHistory(it.borrower.id)) }
            IntentType.GET_INTEREST_SUMMARY -> {
                val effective = stripPortfolioCarryover(i, userText)
                val asOf = resolveQueryAsOfDate(effective, userText)
                val period = effective.entities.timePeriod ?: TimePeriod.ALL_TIME
                if (effective.entities.borrowerName != null || effective.resolvedBorrowerId != null) {
                    withBorrower(effective, mutating = false, hi = hi) { Understanding.Query(LedgerQuery.Interest(period, it.borrower.id, asOf)) }
                } else {
                    Understanding.Query(LedgerQuery.Interest(period, borrowerId = null, asOfDate = asOf))
                }
            }
            IntentType.GET_MONTHLY_SUMMARY -> {
                val month = e.month?.let { runCatching { YearMonth.parse(it) }.getOrNull() }
                    ?: when (e.timePeriod) { TimePeriod.LAST_MONTH -> YearMonth.from(ledger.today).minusMonths(1); else -> YearMonth.from(ledger.today) }
                Understanding.Query(LedgerQuery.Monthly(month))
            }
            IntentType.EXPLAIN_INTEREST -> needsBorrower(i, hi) { bs -> chooseLoan(i, bs, open = false, hi = hi) { Understanding.Query(LedgerQuery.ExplainInterest(it.loan.id)) } }
        }
    }

    private suspend fun outstandingQuery(i: Interpretation, userText: String, asOf: LocalDate?, hi: Boolean): Understanding {
        val effective = stripPortfolioCarryover(i, userText)
        return if (effective.entities.borrowerName != null || effective.resolvedBorrowerId != null) {
            withBorrower(effective, mutating = false, hi = hi) { Understanding.Query(LedgerQuery.Outstanding(it.borrower.id, asOf)) }
        } else {
            Understanding.Query(LedgerQuery.Outstanding(null, asOf))
        }
    }

    /** Clears an inferred borrower name when the user asked an overall/all-loans question without naming anyone or using a pronoun. */
    private fun stripPortfolioCarryover(i: Interpretation, userText: String): Interpretation {
        val name = i.entities.borrowerName
        if (i.resolvedBorrowerId != null || name.isNullOrBlank() || userText.isBlank()) return i
        if (!looksLikePortfolioQuery(userText)) return i
        if (NameMatcher.mentionsBorrower(userText, name)) return i
        if (PERSON_PRONOUN.containsMatchIn(userText) || PERSON_PRONOUN_HINDI.any { userText.contains(it) }) return i
        return i.copy(entities = i.entities.copy(borrowerName = null))
    }

    private fun resolveQueryAsOfDate(i: Interpretation, userText: String): LocalDate? {
        i.entities.date?.let { raw -> runCatching { LocalDate.parse(raw) }.getOrNull()?.let { return it } }
        i.entities.month?.let { raw -> runCatching { YearMonth.parse(raw).atEndOfMonth() }.getOrNull()?.let { return it } }
        if (userText.isBlank()) return null

        ISO_DATE_IN_TEXT.find(userText)?.let { m ->
            runCatching { LocalDate.parse(m.value) }.getOrNull()?.let { return it }
        }
        MONTH_YEAR_IN_TEXT.find(userText)?.let { m ->
            val day = m.groupValues[1].toIntOrNull()
            val month = parseMonthName(m.groupValues[2])
            val year = m.groupValues[3].toIntOrNull()
            if (month != null && year != null) {
                return if (day != null) {
                    runCatching { LocalDate.of(year, month, day) }.getOrNull()
                } else {
                    runCatching { YearMonth.of(year, month).atEndOfMonth() }.getOrNull()
                }
            }
        }
        RELATIVE_DURATION_IN_TEXT.find(userText)?.let { m ->
            val amount = m.groupValues[1].toLongOrNull() ?: return null
            val unit = m.groupValues[2].lowercase()
            return when {
                unit.startsWith("day") -> ledger.today.plusDays(amount)
                unit.startsWith("week") -> ledger.today.plusWeeks(amount)
                unit.startsWith("month") -> ledger.today.plusMonths(amount)
                unit.startsWith("year") -> ledger.today.plusYears(amount)
                else -> null
            }
        }
        return null
    }

    // ------------------------------------------------------------------ add borrower

    private suspend fun addBorrower(i: Interpretation, hi: Boolean): Understanding {
        val name = i.entities.borrowerName ?: return ask(i, "borrower_name", AiStrings.tr(hi, "What is the borrower's name?", "उधारकर्ता का नाम क्या है?"))
        val valid = BorrowerValidator.validate(NewBorrower(name, i.entities.phoneNumber))
        val clean = (valid as? DomainResult.Success)?.value ?: return Understanding.Reject(AiStrings.domainError((valid as DomainResult.Failure).error, hi))
        val existing = ledger.portfolio().borrowers.filter { !it.borrower.isArchived && NameMatcher.normalize(it.borrower.name) == NameMatcher.normalize(clean.name) }
        val rows = listOf(CardRow(AiStrings.tr(hi, "Name", "नाम"), clean.name, true)) +
            listOfNotNull(clean.phoneNumber?.let { CardRow(AiStrings.tr(hi, "Phone", "फ़ोन"), it) })
        val notes = if (existing.isEmpty()) emptyList() else listOf(
            AiStrings.tr(
                hi,
                "You already have ${existing.size} borrower${if (existing.size == 1) "" else "s"} named ${clean.name}. This will add another person with the same name.",
                "आपके खाते में पहले से ${clean.name} नाम के ${existing.size} उधारकर्ता हैं। पुष्टि करने पर इसी नाम से एक नया व्यक्ति जुड़ जाएगा।",
            ),
        )
        return Understanding.Propose(
            AddBorrowerAction(ids.newId(), clean.name, clean.phoneNumber, ConfirmationCard(AiStrings.tr(hi, "Add this borrower?", "यह उधारकर्ता जोड़ें?"), rows, notes)),
        )
    }

    // ------------------------------------------------------------------ create loan

    private suspend fun createLoan(i: Interpretation, userText: String, hi: Boolean): Understanding {
        val e = i.entities
        val resolved = resolveBorrower(i, mutating = true, allowNew = true, hi = hi)
        if (resolved is Resolution.Stop) return resolved.understanding
        val borrowerId: String?; val borrowerName: String; val newName: String?
        when (resolved) {
            is Resolution.Existing -> { borrowerId = resolved.summary.borrower.id; borrowerName = resolved.summary.borrower.name; newName = null }
            is Resolution.New -> { borrowerId = null; borrowerName = resolved.name; newName = resolved.name }
            is Resolution.Stop -> error("unreachable")
        }
        val today = ledger.today
        if (resolved is Resolution.Existing && i.resolvedLoanId != NEW_LOAN && !hasNewLoanCue(userText)) {
            maybeClarifyNewOrEditLoan(i, resolved.summary, borrowerName, userText, today, hi)?.let { return it }
        }
        val who = borrowerName
        val principal = e.principalPaise
        if ("principal" in e.invalidFields || principal == null) {
            return ask(i, "principal", AiStrings.tr(hi, "How much money would you like to lend $who?", "आप $who को कितना पैसा उधार देना चाहते हैं?"))
        }
        if (principal <= 0 || principal > LoanValidator.MAX_PRINCIPAL_PAISE) {
            return Understanding.Reject(AiStrings.tr(hi, "That loan amount isn't valid. Please give an amount greater than zero.", "लोन की यह राशि मान्य नहीं है। कृपया शून्य से अधिक राशि दर्ज करें।"))
        }
        if ("interest_rate" in e.invalidFields || e.rate == null) {
            return ask(
                i,
                "interest_rate",
                AiStrings.tr(
                    hi,
                    "What interest rate should I use for $who's loan? You can say 0 for no interest.",
                    "$who के लोन पर क्या ब्याज दर रखनी है? बिना ब्याज के लिए 0 कह सकते हैं।",
                ),
            )
        }
        val rate = BigDecimal(e.rate)
        val period = e.ratePeriod
        if (rate.signum() > 0 && period == null) {
            return ask(
                i,
                "interest_period",
                AiStrings.tr(hi, "Is that ${e.rate}% per month, per year, per week or per day?", "क्या यह ${e.rate}% प्रति माह, प्रति वर्ष, प्रति सप्ताह या प्रति दिन है?"),
            )
        }
        val ratePeriod = period ?: InterestRatePeriod.MONTHLY
        if (ratePeriod == InterestRatePeriod.CUSTOM && e.customPeriodDays == null) {
            return ask(i, "custom_period_days", AiStrings.tr(hi, "Every how many days does the ${e.rate}% apply?", "यह ${e.rate}% हर कितने दिनों में लागू होता है?"))
        }
        val calc = e.interestType ?: InterestCalculationType.SIMPLE
        var compounding = CompoundingFrequency.NONE
        if (calc == InterestCalculationType.COMPOUND) {
            compounding = e.compounding ?: return ask(
                i,
                "compounding",
                AiStrings.tr(hi, "How often should the interest be added to the balance: monthly, quarterly or yearly?", "ब्याज कितनी बार जोड़ा जाए: मासिक, तिमाही या वार्षिक?"),
            )
        }
        val lending = e.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: today
        if (lending.isAfter(today)) {
            return Understanding.Reject(AiStrings.tr(hi, "The lending date can't be in the future (${DateFormatter.format(lending)}).", "लोन देने की तारीख भविष्य की नहीं हो सकती (${DateFormatter.format(lending, true)})।"))
        }
        val maturity = e.maturityDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        if (maturity != null && !maturity.isAfter(lending)) {
            return Understanding.Reject(AiStrings.tr(hi, "The due date must be after the lending date.", "अंतिम तिथि लोन देने की तारीख के बाद की होनी चाहिए।"))
        }
        val loanType = if (maturity != null) LoanType.FIXED_TERM else LoanType.OPEN_ENDED

        val config = InterestConfiguration(
            id = "draft", calculationType = calc, rate = rate, ratePeriod = ratePeriod,
            customPeriodDays = if (ratePeriod == InterestRatePeriod.CUSTOM) e.customPeriodDays else null,
            dayCountConvention = InterestConfiguration.defaultDayCountFor(ratePeriod),
            compoundingFrequency = compounding, effectiveDate = lending, createdAt = Instant.EPOCH,
        )
        (InterestConfigurationValidator.validate(config) as? DomainResult.Failure)?.let { return Understanding.Reject(AiStrings.domainError(it.error, hi)) }

        val money = Money.ofPaise(principal)
        val rows = mutableListOf(
            CardRow(AiStrings.tr(hi, "Borrower", "उधारकर्ता"), if (newName != null) "$borrowerName ${AiStrings.tr(hi, "(new)", "(नया)")}" else borrowerName, true),
            CardRow(AiStrings.tr(hi, "Amount lent", "दी गई राशि"), money.formatInr(), true),
            CardRow(AiStrings.tr(hi, "Interest", "ब्याज"), AiStrings.interestTermsSummary(rate, ratePeriod, config.customPeriodDays, calc, compounding, hi)),
            CardRow(AiStrings.tr(hi, "Lending date", "लोन देने की तारीख"), DateFormatter.format(lending, hi)),
            CardRow(AiStrings.tr(hi, "Repayment due", "वापसी की अंतिम तिथि"), maturity?.let { DateFormatter.format(it, hi) } ?: AiStrings.tr(hi, "No fixed date", "कोई तय तिथि नहीं")),
        )
        val notes = mutableListOf<String>()
        if (newName != null) {
            notes += AiStrings.tr(
                hi,
                "I couldn't find \"$newName\" in your ledger, so confirming will add them as a new borrower.",
                "आपके खाते में \"$newName\" नाम नहीं मिला, इसलिए पुष्टि करने पर इन्हें नए उधारकर्ता के रूप में जोड़ा जाएगा।",
            )
        }
        // The estimate is produced by the real engine on a throw-away loan: nothing is stored.
        (LoanEstimator.estimate(money, lending, loanType, maturity, config) as? DomainResult.Success)?.value?.forEach { p ->
            val estimateLabel = if (loanType == LoanType.FIXED_TERM) {
                AiStrings.tr(hi, "Owed at due date (if unpaid)", "अंतिम तिथि पर बकाया (बिना भुगतान)")
            } else {
                AiStrings.tr(hi, "Owed on ${DateFormatter.format(p.date)} (if unpaid)", "${DateFormatter.format(p.date, true)} को बकाया (बिना भुगतान)")
            }
            rows += CardRow(estimateLabel, p.totalOutstanding.formatInr())
        }
        val action = CreateLoanAction(
            id = ids.newId(), borrowerId = borrowerId, newBorrowerName = newName, borrowerName = borrowerName, principalPaise = principal,
            lendingDate = lending.toString(), rate = rate.stripTrailingZeros().toPlainString(), ratePeriod = ratePeriod, customPeriodDays = config.customPeriodDays,
            calculationType = calc, compounding = compounding, loanType = loanType, maturityDate = maturity?.toString(),
            card = ConfirmationCard(AiStrings.tr(hi, "Create this loan?", "यह लोन बनाएँ?"), rows, notes),
        )
        return Understanding.Propose(action)
    }

    private fun maybeClarifyNewOrEditLoan(
        i: Interpretation,
        bs: BorrowerSummary,
        borrowerName: String,
        userText: String,
        today: LocalDate,
        hi: Boolean,
    ): Understanding? {
        val openLoans = bs.loans.filter { it.isOpen }.sortedBy { it.loan.lendingDate }
        if (openLoans.isEmpty()) return null
        val e = i.entities
        val candidateDate = e.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: today
        val samePrincipalAndDate = e.principalPaise?.let { p ->
            openLoans.filter { it.loan.principal.amountInPaise == p && it.loan.lendingDate == candidateDate }
        }.orEmpty()
        if (samePrincipalAndDate.isEmpty() && !looksLikeEditRequest(userText)) return null

        val targets = samePrincipalAndDate.ifEmpty { openLoans }
        val newLoanChoice = Choice(
            AiStrings.tr(hi, "Create a new loan", "नया लोन बनाएँ"),
            i.copy(resolvedBorrowerId = bs.borrower.id, resolvedLoanId = NEW_LOAN),
        )
        return if (targets.size == 1) {
            val existing = targets[0]
            val question = AiStrings.tr(
                hi,
                "$borrowerName already has an open loan (${existing.loan.principal.formatInr()} lent on ${DateFormatter.format(existing.loan.lendingDate)}). Would you like to edit this existing loan or create a new loan?",
                "$borrowerName का पहले से एक सक्रिय लोन है (${DateFormatter.format(existing.loan.lendingDate, true)} को ${existing.loan.principal.formatInr()} दिए गए)। क्या आप इसी मौजूदा लोन को बदलना चाहते हैं या नया लोन बनाना चाहते हैं?",
            )
            Understanding.Clarify(
                question,
                listOf(Choice(AiStrings.tr(hi, "Edit existing loan", "मौजूदा लोन बदलें"), editChoiceInterpretation(i, bs, existing)), newLoanChoice),
            )
        } else {
            val question = AiStrings.tr(
                hi,
                "$borrowerName already has ${openLoans.size} open loans. Would you like to edit an existing loan or create a new loan?",
                "$borrowerName के पहले से ${openLoans.size} सक्रिय लोन हैं। क्या आप किसी मौजूदा लोन को बदलना चाहते हैं या नया लोन बनाना चाहते हैं?",
            )
            val editChoices = targets.take(4).map { loan ->
                Choice(
                    AiStrings.tr(
                        hi,
                        "Edit ${loan.loan.principal.formatInr()} loan (${DateFormatter.format(loan.loan.lendingDate)})",
                        "${loan.loan.principal.formatInr()} वाला लोन बदलें (${DateFormatter.format(loan.loan.lendingDate, true)})",
                    ),
                    editChoiceInterpretation(i, bs, loan),
                )
            }
            Understanding.Clarify(question, editChoices + newLoanChoice)
        }
    }

    private fun editChoiceInterpretation(i: Interpretation, bs: BorrowerSummary, target: LoanSummary): Interpretation {
        val cleanedEntities = if (i.entities.date == target.loan.lendingDate.toString()) {
            i.entities.copy(date = null)
        } else {
            i.entities
        }
        return i.copy(
            intent = IntentType.EDIT_LOAN,
            entities = cleanedEntities,
            resolvedBorrowerId = bs.borrower.id,
            resolvedLoanId = target.loan.id,
        )
    }

    // ------------------------------------------------------------------ edit loan

    private suspend fun editLoan(i: Interpretation, hi: Boolean): Understanding {
        val e = i.entities
        if ("principal" in e.invalidFields || "amount" in e.invalidFields) {
            return Understanding.Reject(AiStrings.tr(hi, "That loan amount isn't valid.", "लोन की यह राशि मान्य नहीं है।"))
        }
        if ("interest_rate" in e.invalidFields) {
            return Understanding.Reject(AiStrings.tr(hi, "That interest rate isn't valid.", "यह ब्याज दर मान्य नहीं है।"))
        }
        return withBorrower(i, mutating = true, hi = hi) { bs ->
            chooseLoan(
                i,
                bs,
                open = true,
                emptyOpenMessage = AiStrings.tr(hi, "${bs.borrower.name} has no open loans to edit.", "${bs.borrower.name} का संपादन के लिए कोई सक्रिय लोन नहीं है।"),
                hi = hi,
            ) { summary ->
                val detail = ledger.loanDetail(summary.loan.id)
                    ?: return@chooseLoan Understanding.Reject(AiStrings.tr(hi, "I couldn't load that loan.", "वह लोन लोड नहीं हो सका।"))
                val loan = detail.loan
                val curCfg = detail.currentConfiguration

                val requestedPrincipal = e.principalPaise ?: e.amountPaise
                if (requestedPrincipal != null && (requestedPrincipal <= 0 || requestedPrincipal > LoanValidator.MAX_PRINCIPAL_PAISE)) {
                    return@chooseLoan Understanding.Reject(AiStrings.tr(hi, "That loan amount isn't valid. Please give an amount greater than zero.", "लोन की यह राशि मान्य नहीं है। कृपया शून्य से अधिक राशि दें।"))
                }
                val principalChanged = requestedPrincipal != null && requestedPrincipal != loan.principal.amountInPaise
                val targetPrincipal = requestedPrincipal ?: loan.principal.amountInPaise

                val requestedMaturity = if (e.maturityDate != null) {
                    runCatching { LocalDate.parse(e.maturityDate) }.getOrNull()
                        ?: return@chooseLoan Understanding.Reject(AiStrings.tr(hi, "That due date isn't valid.", "यह अंतिम तिथि मान्य नहीं है।"))
                } else {
                    null
                }
                val maturityChanged = requestedMaturity != null && requestedMaturity != loan.maturityDate
                val targetMaturity = requestedMaturity ?: loan.maturityDate
                val targetLoanType = if (targetMaturity != null) LoanType.FIXED_TERM else loan.loanType
                if (maturityChanged && targetMaturity != null && !targetMaturity.isAfter(loan.lendingDate)) {
                    return@chooseLoan Understanding.Reject(
                        AiStrings.tr(
                            hi,
                            "The due date must be after the lending date (${DateFormatter.format(loan.lendingDate)}).",
                            "अंतिम तिथि लोन देने की तारीख (${DateFormatter.format(loan.lendingDate, true)}) के बाद की होनी चाहिए।",
                        ),
                    )
                }

                val wantTermsChange = principalChanged || maturityChanged
                val termsEditable = !detail.hasFinancialHistory
                if (wantTermsChange && !termsEditable) {
                    return@chooseLoan Understanding.Reject(
                        AiStrings.tr(
                            hi,
                            "${bs.borrower.name}'s loan already has repayments or adjustments recorded, so its amount and due date can't be changed — only the interest rate can be updated going forward.",
                            "${bs.borrower.name} के इस लोन पर पहले से भुगतान या समायोजन दर्ज हैं, इसलिए राशि और अंतिम तिथि नहीं बदली जा सकतीं — केवल आगे की ब्याज दर बदली जा सकती है।",
                        ),
                    )
                }
                if (wantTermsChange) {
                    val initialCfg = detail.configurations.minByOrNull { it.effectiveDate } ?: curCfg
                    val candidate = NewLoan(
                        loan.borrowerId, Money.ofPaise(targetPrincipal), loan.lendingDate,
                        targetLoanType, targetMaturity, loan.interestConfigurationId, loan.notes, loan.status,
                    )
                    (LoanValidator.validateNewLoan(candidate, initialCfg) as? DomainResult.Failure)?.let {
                        return@chooseLoan Understanding.Reject(AiStrings.domainError(it.error, hi))
                    }
                }

                val reqRate = if (e.rate != null) {
                    runCatching { BigDecimal(e.rate) }.getOrNull()
                        ?: return@chooseLoan Understanding.Reject(AiStrings.tr(hi, "That interest rate isn't valid.", "यह ब्याज दर मान्य नहीं है।"))
                } else {
                    null
                }
                val targetRate = reqRate ?: curCfg.rate
                val targetPeriod = e.ratePeriod ?: curCfg.ratePeriod
                val targetCustomDays = when {
                    targetPeriod != InterestRatePeriod.CUSTOM -> null
                    e.customPeriodDays != null -> e.customPeriodDays
                    targetPeriod == curCfg.ratePeriod -> curCfg.customPeriodDays
                    else -> return@chooseLoan ask(
                        i,
                        "custom_period_days",
                        AiStrings.tr(
                            hi,
                            "Every how many days does the ${targetRate.stripTrailingZeros().toPlainString()}% apply?",
                            "यह ${targetRate.stripTrailingZeros().toPlainString()}% हर कितने दिनों में लागू होता है?",
                        ),
                    )
                }

                val wantCalcChange = (e.interestType != null && e.interestType != curCfg.calculationType) ||
                    (curCfg.calculationType == InterestCalculationType.COMPOUND && e.compounding != null && e.compounding != curCfg.compoundingFrequency)
                val wantRateChange = targetRate.compareTo(curCfg.rate) != 0 ||
                    targetPeriod != curCfg.ratePeriod ||
                    targetCustomDays != curCfg.customPeriodDays ||
                    wantCalcChange

                if (!wantTermsChange && !wantRateChange) {
                    val nothingSpecified = e.rate == null && e.ratePeriod == null && requestedPrincipal == null && requestedMaturity == null
                    return@chooseLoan if (nothingSpecified) {
                        Understanding.Clarify(
                            AiStrings.tr(
                                hi,
                                "What would you like to change on ${bs.borrower.name}'s ${loan.principal.formatInr()} loan — the interest rate, amount, or due date?",
                                "${bs.borrower.name} के ${loan.principal.formatInr()} वाले लोन में आप क्या बदलना चाहते हैं — ब्याज दर, राशि या अंतिम तिथि?",
                            ),
                        )
                    } else {
                        val curLabel = AiStrings.rateLabel(curCfg.rate, curCfg.ratePeriod, curCfg.customPeriodDays, hi)
                        Understanding.Reply(
                            AiStrings.tr(
                                hi,
                                "${bs.borrower.name}'s ${loan.principal.formatInr()} loan already uses those terms ($curLabel).",
                                "${bs.borrower.name} के ${loan.principal.formatInr()} वाले लोन में पहले से यही शर्तें लागू हैं ($curLabel)।",
                            ),
                        )
                    }
                }

                val minRateDate = maxOf(curCfg.effectiveDate.plusDays(1), detail.latestEntryDate ?: curCfg.effectiveDate.plusDays(1))
                val effectiveDate: LocalDate? = if (wantRateChange) {
                    val explicitDate = if (e.date != null && e.date != loan.lendingDate.toString()) {
                        runCatching { LocalDate.parse(e.date) }.getOrNull()
                            ?: return@chooseLoan Understanding.Reject(AiStrings.tr(hi, "That effective date isn't valid.", "यह लागू होने की तारीख मान्य नहीं है।"))
                    } else {
                        null
                    }
                    if (explicitDate != null && explicitDate.isBefore(minRateDate)) {
                        return@chooseLoan Understanding.Reject(
                            AiStrings.tr(
                                hi,
                                "The new interest rate must take effect on or after ${DateFormatter.format(minRateDate)}.",
                                "नई ब्याज दर ${DateFormatter.format(minRateDate, true)} या उसके बाद से लागू होनी चाहिए।",
                            ),
                        )
                    }
                    val resolvedDate = explicitDate ?: maxOf(ledger.today, minRateDate)
                    val nextCfg = curCfg.copy(
                        id = "draft",
                        calculationType = e.interestType ?: curCfg.calculationType,
                        compoundingFrequency = e.compounding ?: curCfg.compoundingFrequency,
                        rate = targetRate,
                        ratePeriod = targetPeriod,
                        customPeriodDays = targetCustomDays,
                        effectiveDate = resolvedDate,
                        createdAt = Instant.EPOCH,
                    )
                    (InterestConfigurationValidator.validateRateChange(curCfg, nextCfg) as? DomainResult.Failure)?.let {
                        return@chooseLoan Understanding.Reject(AiStrings.domainError(it.error, hi))
                    }
                    resolvedDate
                } else {
                    null
                }

                val rows = mutableListOf(
                    CardRow(AiStrings.tr(hi, "Borrower", "उधारकर्ता"), bs.borrower.name, true),
                    CardRow(
                        AiStrings.tr(hi, "Loan", "लोन"),
                        AiStrings.tr(
                            hi,
                            "${loan.principal.formatInr()} lent on ${DateFormatter.format(loan.lendingDate)}",
                            "${DateFormatter.format(loan.lendingDate, true)} को ${loan.principal.formatInr()}",
                        ),
                    ),
                )
                if (principalChanged) {
                    rows += CardRow(AiStrings.tr(hi, "Amount lent", "दी गई राशि"), "${loan.principal.formatInr()} → ${Money.ofPaise(targetPrincipal).formatInr()}", true)
                }
                if (maturityChanged) {
                    val noFixed = AiStrings.tr(hi, "No fixed date", "कोई तय तिथि नहीं")
                    val was = loan.maturityDate?.let { DateFormatter.format(it, hi) } ?: noFixed
                    val now = targetMaturity?.let { DateFormatter.format(it, hi) } ?: noFixed
                    rows += CardRow(AiStrings.tr(hi, "Repayment due", "वापसी की अंतिम तिथि"), "$was → $now", true)
                }
                val curRateStr = curCfg.rate.stripTrailingZeros().toPlainString()
                val newRateStr = targetRate.stripTrailingZeros().toPlainString()
                val notes = mutableListOf<String>()
                if (wantRateChange) {
                    val oldLabel = AiStrings.rateLabel(curCfg.rate, curCfg.ratePeriod, curCfg.customPeriodDays, hi)
                    val newLabel = AiStrings.rateLabel(targetRate, targetPeriod, targetCustomDays, hi)
                    rows += CardRow(AiStrings.tr(hi, "Interest", "ब्याज"), "$oldLabel → $newLabel", true)
                    rows += CardRow(AiStrings.tr(hi, "Takes effect", "लागू होने की तारीख"), DateFormatter.format(effectiveDate!!, hi))
                    if (effectiveDate.isAfter(ledger.today)) {
                        notes += AiStrings.tr(
                            hi,
                            "The new rate starts from ${DateFormatter.format(effectiveDate)} because the current rate took effect on ${DateFormatter.format(curCfg.effectiveDate)}.",
                            "नई दर ${DateFormatter.format(effectiveDate, true)} से लागू होगी क्योंकि वर्तमान दर ${DateFormatter.format(curCfg.effectiveDate, true)} से शुरू हुई थी।",
                        )
                    }
                }
                if (principalChanged) {
                    notes += AiStrings.tr(
                        hi,
                        "Changing the loan amount adjusts its original principal before any repayments.",
                        "लोन की राशि बदलने पर किसी भुगतान से पहले का मूलधन अपडेट हो जाएगा।",
                    )
                }

                val action = EditLoanAction(
                    id = ids.newId(),
                    loanId = loan.id,
                    borrowerId = bs.borrower.id,
                    borrowerName = bs.borrower.name,
                    expectedVersion = loan.version,
                    lendingDate = loan.lendingDate.toString(),
                    termsEditable = termsEditable,
                    currentPrincipalPaise = loan.principal.amountInPaise,
                    newPrincipalPaise = targetPrincipal.takeIf { principalChanged },
                    currentLoanType = loan.loanType,
                    currentMaturityDate = loan.maturityDate?.toString(),
                    newMaturityDate = targetMaturity?.toString()?.takeIf { maturityChanged },
                    currentRate = curRateStr,
                    currentRatePeriod = curCfg.ratePeriod,
                    currentCustomPeriodDays = curCfg.customPeriodDays,
                    newRate = newRateStr.takeIf { wantRateChange },
                    newRatePeriod = targetPeriod.takeIf { wantRateChange },
                    newCustomPeriodDays = targetCustomDays.takeIf { wantRateChange },
                    rateEffectiveDate = effectiveDate?.toString(),
                    card = ConfirmationCard(AiStrings.tr(hi, "Edit this loan?", "यह लोन बदलें?"), rows, notes),
                )
                Understanding.Propose(action)
            }
        }
    }

    // ------------------------------------------------------------------ repayment

    private suspend fun recordRepayment(i: Interpretation, hi: Boolean): Understanding {
        val e = i.entities
        return withBorrower(i, mutating = true, hi = hi) { bs ->
            val amount = e.amountPaise
            if ("amount" in e.invalidFields || amount == null) {
                return@withBorrower ask(i, "amount", AiStrings.tr(hi, "How much did ${bs.borrower.name} pay?", "${bs.borrower.name} ने कितना भुगतान किया?"))
            }
            if (amount <= 0) {
                return@withBorrower Understanding.Reject(AiStrings.tr(hi, "A repayment must be more than zero.", "भुगतान की राशि शून्य से अधिक होनी चाहिए।"))
            }
            chooseLoan(i, bs, open = true, hi = hi) { loan ->
                val today = ledger.today
                val date = e.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: today
                if (date.isAfter(today)) {
                    return@chooseLoan Understanding.Reject(AiStrings.tr(hi, "A repayment can't be dated in the future (${DateFormatter.format(date)}).", "भुगतान की तारीख भविष्य की नहीं हो सकती (${DateFormatter.format(date, true)})।"))
                }
                val id = ids.newId()
                when (val p = ledger.preview(NewRepayment(loan.loan.id, Money.ofPaise(amount), date, PaymentMethod.CASH, id = id))) {
                    is DomainResult.Failure -> Understanding.Reject(
                        when (val err = p.error) {
                            is com.daraza.app.domain.error.DomainError.RepaymentExceedsBalance -> AiStrings.tr(
                                hi,
                                "${Money.ofPaise(amount).formatInr()} is more than the ${Money.ofPaise(err.outstandingInPaise).formatInr()} ${bs.borrower.name} owes on that loan.",
                                "${Money.ofPaise(amount).formatInr()} उस लोन पर ${bs.borrower.name} के कुल बकाया ${Money.ofPaise(err.outstandingInPaise).formatInr()} से अधिक है।",
                            )
                            else -> AiStrings.domainError(err, hi)
                        },
                    )
                    is DomainResult.Success -> {
                        val v = p.value
                        val rows = listOf(
                            CardRow(AiStrings.tr(hi, "Borrower", "उधारकर्ता"), bs.borrower.name, true),
                            CardRow(
                                AiStrings.tr(hi, "Loan", "लोन"),
                                AiStrings.tr(
                                    hi,
                                    "${loan.loan.principal.formatInr()} lent on ${DateFormatter.format(loan.loan.lendingDate)}",
                                    "${DateFormatter.format(loan.loan.lendingDate, true)} को ${loan.loan.principal.formatInr()}",
                                ),
                            ),
                            CardRow(AiStrings.tr(hi, "Payment received", "प्राप्त भुगतान"), v.amount.formatInr(), true),
                            CardRow(AiStrings.tr(hi, "Date", "तारीख"), DateFormatter.format(v.repaymentDate, hi)),
                            CardRow(AiStrings.tr(hi, "Goes to interest", "ब्याज में जाएगा"), v.toInterest.formatInr()),
                            CardRow(AiStrings.tr(hi, "Goes to principal", "मूलधन में जाएगा"), v.toPrincipal.formatInr()),
                            CardRow(AiStrings.tr(hi, "Still owed afterwards", "इसके बाद बकाया"), v.remainingTotal.formatInr(), true),
                        )
                        val notes = if (v.settlesLoan) listOf(AiStrings.tr(hi, "This pays the loan off in full.", "इससे यह लोन पूरी तरह चुकता हो जाएगा।")) else emptyList()
                        Understanding.Propose(
                            RecordRepaymentAction(
                                id, loan.loan.id, bs.borrower.name, amount, date.toString(),
                                ConfirmationCard(AiStrings.tr(hi, "Record this repayment?", "यह भुगतान दर्ज करें?"), rows, notes),
                            ),
                        )
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ loan and borrower resolution

    private suspend fun chooseLoan(
        i: Interpretation,
        bs: BorrowerSummary,
        open: Boolean,
        emptyOpenMessage: String? = null,
        hi: Boolean = false,
        onLoan: suspend (LoanSummary) -> Understanding,
    ): Understanding {
        val loans = bs.loans.filter { if (open) it.isOpen else it.status.countsInTotalsPublic() }
        i.resolvedLoanId?.let { id -> loans.firstOrNull { it.loan.id == id }?.let { return onLoan(it) } }
        return when {
            loans.isEmpty() -> Understanding.Reject(
                if (open) emptyOpenMessage ?: AiStrings.tr(hi, "${bs.borrower.name} has no open loans, so there is nothing to repay.", "${bs.borrower.name} का कोई सक्रिय लोन नहीं है।")
                else AiStrings.tr(hi, "${bs.borrower.name} has no loans yet.", "${bs.borrower.name} का अभी कोई लोन नहीं है।"),
            )
            loans.size == 1 -> onLoan(loans[0])
            else -> Understanding.Clarify(
                AiStrings.tr(
                    hi,
                    "${bs.borrower.name} has ${loans.size} ${if (open) "open " else ""}loans. Which one do you mean?",
                    "${bs.borrower.name} के ${loans.size} ${if (open) "सक्रिय " else ""}लोन हैं। आप किस लोन की बात कर रहे हैं?",
                ),
                loans.sortedBy { it.loan.lendingDate }.map { l ->
                    Choice(
                        AiStrings.tr(
                            hi,
                            "${l.loan.principal.formatInr()} lent ${DateFormatter.format(l.loan.lendingDate)} · owes ${l.outstanding.formatInr()}",
                            "${DateFormatter.format(l.loan.lendingDate, true)} को ${l.loan.principal.formatInr()} · बकाया ${l.outstanding.formatInr()}",
                        ),
                        i.copy(resolvedBorrowerId = bs.borrower.id, resolvedLoanId = l.loan.id),
                    )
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

    private suspend fun needsBorrower(i: Interpretation, hi: Boolean, then: suspend (BorrowerSummary) -> Understanding): Understanding =
        if (i.entities.borrowerName == null && i.resolvedBorrowerId == null) {
            ask(i, "borrower_name", AiStrings.tr(hi, "Which borrower do you mean?", "आप किस उधारकर्ता की बात कर रहे हैं?"))
        } else {
            withBorrower(i, mutating = false, hi = hi, then = then)
        }

    private suspend fun withBorrower(i: Interpretation, mutating: Boolean, hi: Boolean, then: suspend (BorrowerSummary) -> Understanding): Understanding =
        when (val r = resolveBorrower(i, mutating, allowNew = false, hi = hi)) {
            is Resolution.Existing -> then(r.summary)
            is Resolution.Stop -> r.understanding
            is Resolution.New -> error("unreachable")
        }

    /**
     * Never guesses between people. One exact or one partial match is used (the confirmation card always shows the full name);
     * several matches become a question; only a near-miss spelling becomes a "did you mean" question.
     */
    private suspend fun resolveBorrower(i: Interpretation, mutating: Boolean, allowNew: Boolean, hi: Boolean): Resolution {
        val borrowers = ledger.portfolio().borrowers.filter { !mutating || !it.borrower.isArchived }
        if (i.resolvedBorrowerId == NEW_BORROWER && allowNew) i.entities.borrowerName?.let { return Resolution.New(it.trim()) }
        i.resolvedBorrowerId?.let { id -> borrowers.firstOrNull { it.borrower.id == id }?.let { return Resolution.Existing(it) } }
        val name = i.entities.borrowerName?.trim()?.takeIf { it.isNotEmpty() }
            ?: return Resolution.Stop(ask(i, "borrower_name", AiStrings.tr(hi, "Who is this for?", "यह किसके लिए है?")))
        val match = NameMatcher.find(name, borrowers.map { it.borrower.id to it.borrower.name })
        val byId = borrowers.associateBy { it.borrower.id }
        fun describe(b: BorrowerSummary): String = buildString {
            append(b.borrower.name)
            b.borrower.phoneNumber?.takeIf { it.length >= 4 }?.let { append(" · …").append(it.takeLast(4)) }
            if (b.openLoanCount > 0) append(AiStrings.tr(hi, " · owes ", " · बकाया ")).append(b.totalOutstanding.formatInr())
            else append(AiStrings.tr(hi, " · no open loans", " · कोई सक्रिय लोन नहीं"))
        }
        if (match.crossScript && allowNew && match.quality != NameMatcher.Quality.NONE) {
            val question = if (match.ids.size == 1) {
                val existingName = byId.getValue(match.ids[0]).borrower.name
                AiStrings.tr(
                    hi,
                    "I found \"$existingName\" in your ledger (matching \"$name\"). Should I use this existing borrower or add \"$name\" as a new one?",
                    "आपके खाते में \"$existingName\" मिला (\"$name\" से मिलता हुआ)। क्या मैं इसी मौजूदा उधारकर्ता को चुनूँ या \"$name\" को नया उधारकर्ता जोड़ूँ?",
                )
            } else {
                AiStrings.tr(
                    hi,
                    "I found ${match.ids.size} existing borrowers matching \"$name\". Which one do you mean, or is this a new borrower?",
                    "\"$name\" से मिलते ${match.ids.size} मौजूदा उधारकर्ता मिले। आप किसे चुनना चाहते हैं, या यह नया उधारकर्ता है?",
                )
            }
            return Resolution.Stop(
                Understanding.Clarify(
                    question,
                    match.ids.take(4).map { id ->
                        Choice("${AiStrings.tr(hi, "Use existing: ", "मौजूदा चुनें: ")}${describe(byId.getValue(id))}", i.copy(resolvedBorrowerId = id))
                    } + Choice(
                        AiStrings.tr(hi, "No, add \"$name\" as a new borrower", "नहीं, \"$name\" को नए उधारकर्ता के रूप में जोड़ें"),
                        i.copy(resolvedBorrowerId = NEW_BORROWER),
                    ),
                ),
            )
        }
        return when (match.quality) {
            NameMatcher.Quality.EXACT, NameMatcher.Quality.PARTIAL -> when (match.ids.size) {
                1 -> Resolution.Existing(byId.getValue(match.ids[0]))
                else -> Resolution.Stop(Understanding.Clarify(
                    AiStrings.tr(
                        hi,
                        "You have ${match.ids.size} borrowers matching \"$name\". Which one do you mean?",
                        "\"$name\" नाम से मिलते ${match.ids.size} उधारकर्ता हैं। आप किसकी बात कर रहे हैं?",
                    ),
                    match.ids.map { id -> Choice(describe(byId.getValue(id)), i.copy(resolvedBorrowerId = id)) },
                ))
            }
            NameMatcher.Quality.FUZZY -> Resolution.Stop(Understanding.Clarify(
                AiStrings.tr(hi, "I couldn't find \"$name\" exactly. Did you mean one of these?", "\"$name\" ठीक से नहीं मिला। क्या आपका मतलब इनमें से किसी से था?"),
                match.ids.take(4).map { id -> Choice(describe(byId.getValue(id)), i.copy(resolvedBorrowerId = id)) } +
                    if (allowNew) listOf(Choice(AiStrings.tr(hi, "No, add \"$name\" as a new borrower", "नहीं, \"$name\" को नए उधारकर्ता के रूप में जोड़ें"), i.copy(resolvedBorrowerId = NEW_BORROWER))) else emptyList(),
            ))
            NameMatcher.Quality.NONE ->
                if (allowNew) Resolution.New(name)
                else Resolution.Stop(Understanding.Reject(AiStrings.tr(hi, "I couldn't find a borrower named \"$name\" in your ledger.", "आपके खाते में \"$name\" नाम का कोई उधारकर्ता नहीं मिला।")))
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
        /** Sentinel for "the user explicitly chose to create a new loan rather than edit an existing one". */
        const val NEW_LOAN = "new_loan"

        private val NEW_LOAN_CUE = Regex(
            """\b(new loan|another loan|second loan|add loan|create loan|naya loan|nava loan|dusra loan|doosra loan)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val NEW_LOAN_HINDI = listOf("नया लोन", "नई लोन", "नया कर्ज़", "दूसरा लोन", "और एक लोन")
        private val EDIT_CUE = Regex(
            """\b(edit|update|change|modify|correct|revise|adjust|instead|kar do|kardo|kar de|karde|badlo|badal do)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val EDIT_HINDI = listOf("कर दो", "करदो", "कर दे", "करदे", "बदलो", "बदल दो", "सुधार", "चेंज", "अपडेट", "एडिट")
        private val PORTFOLIO_QUERY_CUE = Regex(
            """\b(in total|total of|total money|all loans|both loans|all borrowers|both borrowers|everyone|everybody|overall|altogether|combined|will i earn|will i get|i earn|i get|sabka|sabhi|dono loan|kul|kitna milega)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val PORTFOLIO_QUERY_HINDI = listOf("सबका", "दोनों लोन", "कुल", "सभी लोन")
        private val PERSON_PRONOUN = Regex(
            """\b(he|him|his|she|her|hers|they|them|their|uska|uski|uske|unse|unka|unki|unke|inhe|unhe|isse)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val PERSON_PRONOUN_HINDI = listOf("उसका", "उसकी", "उसके", "उनसे", "उनका", "उनकी", "उनके", "इसका", "इसकी")
        private val ISO_DATE_IN_TEXT = Regex("""\b\d{4}-\d{2}-\d{2}\b""")
        private val MONTH_YEAR_IN_TEXT = Regex(
            """\b(?:([0-3]?\d)(?:st|nd|rd|th)?\s+)?(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\s*,?\s*(20\d{2})\b""",
            RegexOption.IGNORE_CASE,
        )
        private val RELATIVE_DURATION_IN_TEXT = Regex(
            """\b(?:after|in|within|by)\s+(\d{1,2})\s+(days?|weeks?|months?|years?)\b""",
            RegexOption.IGNORE_CASE,
        )

        private fun parseMonthName(token: String): Int? = when (token.lowercase().take(3)) {
            "jan" -> 1; "feb" -> 2; "mar" -> 3; "apr" -> 4; "may" -> 5; "jun" -> 6
            "jul" -> 7; "aug" -> 8; "sep" -> 9; "oct" -> 10; "nov" -> 11; "dec" -> 12
            else -> null
        }

        private fun hasNewLoanCue(text: String): Boolean =
            text.isNotBlank() && (NEW_LOAN_CUE.containsMatchIn(text) || NEW_LOAN_HINDI.any { text.contains(it) })

        private fun looksLikeEditRequest(text: String): Boolean =
            text.isNotBlank() && !hasNewLoanCue(text) && (EDIT_CUE.containsMatchIn(text) || EDIT_HINDI.any { text.contains(it) })

        private fun looksLikePortfolioQuery(text: String): Boolean =
            PORTFOLIO_QUERY_CUE.containsMatchIn(text) || PORTFOLIO_QUERY_HINDI.any { text.contains(it) }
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
    is EditLoanAction -> Interpretation(
        IntentType.EDIT_LOAN,
        Entities(
            borrowerName = borrowerName,
            principalPaise = newPrincipalPaise ?: currentPrincipalPaise,
            rate = newRate ?: currentRate,
            ratePeriod = newRatePeriod ?: currentRatePeriod,
            customPeriodDays = newCustomPeriodDays ?: currentCustomPeriodDays,
            maturityDate = newMaturityDate ?: currentMaturityDate,
            date = rateEffectiveDate,
        ),
        resolvedBorrowerId = borrowerId,
        resolvedLoanId = loanId,
    )
    is RecordRepaymentAction -> Interpretation(IntentType.RECORD_REPAYMENT, Entities(borrowerName = borrowerName, amountPaise = amountPaise, date = date), resolvedLoanId = loanId)
}

