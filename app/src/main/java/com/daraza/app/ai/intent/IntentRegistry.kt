package com.daraza.app.ai.intent

import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanType

/**
 * Declarative specification for one NLU intent in Daraza.
 * Used by Kotlin validation (`NluValidator`), regression test generation, and architecture docs —
 * never auto-appended to `IntentSchema.compactLocalPrompt`.
 */
data class IntentSpec(
    val intent: IntentType,
    val id: String = intent.name.lowercase(),
    val description: String,
    val requiredEntities: List<String> = emptyList(),
    val optionalEntities: List<String> = emptyList(),
    val fieldConstraints: Map<String, String> = emptyMap(),
    val clarificationOrder: List<String> = emptyList(),
    val validationRules: List<String> = emptyList(),
    val isReadOnly: Boolean = !intent.changesData,
    val requiresConfirmation: Boolean = intent.changesData,
) {
    val mutating: Boolean get() = !isReadOnly
}

/**
 * Central schema registry for all supported [IntentType] operations.
 * Adding a new intent starts by registering an [IntentSpec] here, implementing focused validation/execution
 * rules, and adding labeled cases to the evaluation corpus.
 */
object IntentRegistry {
    private val orderedSpecs: List<IntentSpec> = listOf(
        IntentSpec(
            intent = IntentType.ADD_BORROWER,
            description = "Add a new borrower contact to the ledger after explicit confirmation.",
            requiredEntities = listOf("borrower"),
            optionalEntities = listOf("phone_number"),
            fieldConstraints = mapOf(
                "borrower" to "Non-blank person name validated by BorrowerValidator.",
                "phone_number" to "Optional valid phone string.",
            ),
            clarificationOrder = listOf("borrower_name"),
            validationRules = listOf(
                "Warn when another non-archived borrower already shares the same normalized name.",
                "Require explicit confirmation card before saving.",
            ),
        ),
        IntentSpec(
            intent = IntentType.CREATE_LOAN,
            description = "Propose creating a new loan (simple or compound, open-ended or fixed-term) to a borrower.",
            requiredEntities = listOf("borrower", "principal", "interest_rate"),
            optionalEntities = listOf("rate_period", "custom_period_days", "interest_type", "compounding", "loan_type", "date", "maturity_date"),
            fieldConstraints = mapOf(
                "principal" to "Strictly positive paise (1..MAX_PRINCIPAL_PAISE), Indian rupees (INR) only.",
                "interest_rate" to "Non-negative decimal percent; 0 is allowed.",
                "rate_period" to "Required whenever interest_rate > 0.",
                "compounding" to "Required when interest_type == COMPOUND.",
                "date" to "ISO lending date not in the future (defaults to today).",
                "maturity_date" to "Required for FIXED_TERM loans and must be after lending date.",
            ),
            clarificationOrder = listOf("borrower_name", "principal", "interest_rate", "interest_period", "custom_period_days", "compounding", "loan_type", "maturity_date"),
            validationRules = listOf(
                "Check existing open loan disambiguation before proposing a duplicate.",
                "Respect pending unconfirmed proposal if user is tweaking terms.",
                "Never calculate interest in the LLM; estimates come from LoanEstimator.",
            ),
        ),
        IntentSpec(
            intent = IntentType.EDIT_LOAN,
            description = "Propose modifying terms of an existing open loan while enforcing ledger history locks.",
            requiredEntities = listOf("borrower_or_loan", "at_least_one_changed_field"),
            optionalEntities = listOf("principal", "interest_rate", "rate_period", "custom_period_days", "interest_type", "compounding", "loan_type", "maturity_date", "date"),
            fieldConstraints = mapOf(
                "termsEditable" to "Principal and maturity_date can change only when !detail.hasFinancialHistory.",
                "effectiveDate" to "Forward rate changes must be on or after max(currentConfig.effectiveDate + 1, latestEntryDate + 1).",
            ),
            clarificationOrder = listOf("borrower_name", "loan_id", "changed_field", "custom_period_days"),
            validationRules = listOf(
                "Reject principal/due-date edits on loans with existing repayments or financial adjustments.",
                "Validate rate transitions via InterestConfigurationValidator.validateRateChange.",
            ),
        ),
        IntentSpec(
            intent = IntentType.RECORD_REPAYMENT,
            description = "Propose recording a completed repayment received from a borrower with interest/principal allocation preview.",
            requiredEntities = listOf("borrower_or_loan", "amount"),
            optionalEntities = listOf("date", "interest_basis"),
            fieldConstraints = mapOf(
                "amount" to "Strictly positive paise and <= total outstanding.",
                "date" to "Past or today ISO date; vague months prompt exact day choices.",
                "interest_basis" to "Ask REMAINING_PRINCIPAL vs FULL_PRINCIPAL when partial payment reduces principal on interest-bearing loan.",
            ),
            clarificationOrder = listOf("borrower_name", "loan_id", "amount", "date", "interest_basis"),
            validationRules = listOf(
                "Never convert future promises ('Woh kal lauta dega') into completed repayments.",
                "Preview allocation strictly through LedgerGateway.preview / LoanOperations.",
            ),
        ),
        IntentSpec(
            intent = IntentType.SIMULATE_REPAYMENT,
            description = "Read-only what-if simulation showing how a hypothetical payment affects principal and future interest.",
            requiredEntities = listOf("borrower_or_loan", "amount", "date"),
            optionalEntities = listOf("interest_basis"),
            fieldConstraints = mapOf(
                "amount" to "Positive paise; offers interest-only / half-principal / full-balance choices when missing.",
                "date" to "On or after loan lendingDate; never invents today without date cue.",
            ),
            clarificationOrder = listOf("borrower_name", "loan_id", "amount", "date", "interest_basis"),
            validationRules = listOf("Completely read-only via LedgerGateway.simulateRepayment."),
        ),
        IntentSpec(
            intent = IntentType.GET_BORROWER_DETAILS,
            description = "Read-only lookup of a borrower's overall balance, loans, or active borrower count.",
            optionalEntities = listOf("borrower", "focus", "date", "time_period"),
            clarificationOrder = listOf("borrower_name"),
            validationRules = listOf("Routes to Outstanding when a specific date is given, or ActiveBorrowerCount when focus == ACTIVE_BORROWER_COUNT."),
        ),
        IntentSpec(
            intent = IntentType.GET_LOAN_DETAILS,
            description = "Read-only lookup of a borrower's loans and lending/due dates.",
            requiredEntities = listOf("borrower"),
            optionalEntities = listOf("loan_id"),
            clarificationOrder = listOf("borrower_name"),
            validationRules = listOf("Clarifies ambiguous borrower names; supports multi-borrower comparisons."),
        ),
        IntentSpec(
            intent = IntentType.GET_OUTSTANDING_BALANCE,
            description = "Read-only query for current or projected balance owed by one borrower, selected borrowers, or whole portfolio.",
            optionalEntities = listOf("borrower", "date", "time_period", "month", "focus"),
            validationRules = listOf("Routes TOP_BORROWER focus to TopBorrowers; supports multi-borrower subsets."),
        ),
        IntentSpec(
            intent = IntentType.GET_INTEREST_SUMMARY,
            description = "Read-only query for accrued, received, remaining, or projected interest (and rate-per-day/month/year).",
            optionalEntities = listOf("borrower", "date", "time_period", "month"),
            validationRules = listOf("Never misinterpret interest queries ('Kitna byaaj mila?') as repayments."),
        ),
        IntentSpec(
            intent = IntentType.GET_OVERDUE_LOANS,
            description = "Read-only list of overdue fixed-term loans.",
            optionalEntities = emptyList(),
            validationRules = listOf("Read-only LedgerQuery.Overdue."),
        ),
        IntentSpec(
            intent = IntentType.GET_TOTAL_LENT,
            description = "Read-only summary of total principal lent across open loans (or for a specific borrower when named).",
            optionalEntities = listOf("borrower", "date"),
            validationRules = listOf("Redirects to borrower-specific or projected balance when scoped by user text."),
        ),
        IntentSpec(
            intent = IntentType.GET_REPAYMENT_HISTORY,
            description = "Read-only list of repayments recorded for a borrower.",
            requiredEntities = listOf("borrower"),
            clarificationOrder = listOf("borrower_name"),
            validationRules = listOf("Requires resolved borrower without guessing between similarly named borrowers."),
        ),
        IntentSpec(
            intent = IntentType.GET_MONTHLY_SUMMARY,
            description = "Read-only monthly ledger summary (lending, repayments, net activity) for a given month.",
            optionalEntities = listOf("month", "time_period", "borrower", "date"),
            validationRules = listOf("Defaults to current month of ledger.today when no month/LAST_MONTH specified."),
        ),
        IntentSpec(
            intent = IntentType.EXPLAIN_INTEREST,
            description = "Read-only plain-language breakdown of how interest was calculated on a loan.",
            requiredEntities = listOf("borrower", "loan_id"),
            optionalEntities = listOf("date"),
            clarificationOrder = listOf("borrower_name", "loan_id"),
            validationRules = listOf("Future projection dates redirect to interestSummaryQuery instead of single-loan explain."),
        ),
        IntentSpec(
            intent = IntentType.GENERAL_QUESTION,
            description = "General question or concept explanation answered read-only with anti-echo protection.",
            optionalEntities = emptyList(),
            validationRules = listOf("Anti-echo filter falls back to domain concept answer or capability summary."),
        ),
        IntentSpec(
            intent = IntentType.CLARIFICATION_REQUIRED,
            description = "Request needing clarification before proceeding; asks a focused question.",
            optionalEntities = emptyList(),
            validationRules = listOf("Redirects to borrower query when user text unambiguously asks about an active borrower."),
        ),
        IntentSpec(
            intent = IntentType.UNKNOWN_INTENT,
            description = "Fallback for unrecognized/out-of-scope utterances without triggering mutations.",
            optionalEntities = emptyList(),
            validationRules = listOf("Provides helpful guidance or concept answer; never mutates state."),
        ),
    )

    val specs: Map<IntentType, IntentSpec> = orderedSpecs.associateBy { it.intent }

    init {
        check(specs.size == IntentType.entries.size) {
            "IntentRegistry missing specs for: ${IntentType.entries.filter { it !in specs }}"
        }
    }

    fun specFor(intent: IntentType): IntentSpec = specs.getValue(intent)

    fun byId(id: String): IntentSpec? = specs.values.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) }

    fun allSpecs(): List<IntentSpec> = orderedSpecs

    /**
     * Computes declaratively which required/conditional entity slots are absent in [interpretation].
     * Follows [IntentSpec.clarificationOrder] rather than trusting model-reported `missingFields`.
     */
    fun missingRequiredFields(interpretation: Interpretation): List<String> {
        val e = interpretation.entities
        val hasBorrower = !e.borrowerName.isNullOrBlank() || !interpretation.resolvedBorrowerId.isNullOrBlank()
        val hasLoan = !interpretation.resolvedLoanId.isNullOrBlank()
        val missing = mutableListOf<String>()

        when (interpretation.intent) {
            IntentType.ADD_BORROWER, IntentType.GET_REPAYMENT_HISTORY -> {
                if (!hasBorrower) missing += "borrower_name"
            }
            IntentType.GET_LOAN_DETAILS, IntentType.GET_BORROWER_DETAILS -> {
                if (!hasBorrower && e.focus != QueryFocus.ACTIVE_BORROWER_COUNT) missing += "borrower_name"
            }
            IntentType.EXPLAIN_INTEREST -> {
                if (!hasBorrower) missing += "borrower_name"
                if (!hasLoan) missing += "loan_id"
            }
            IntentType.CREATE_LOAN -> {
                if (!hasBorrower) missing += "borrower_name"
                if (e.principalPaise == null && e.amountPaise == null) missing += "principal"
                val rateNum = e.rate?.toBigDecimalOrNull()
                if (e.rate.isNullOrBlank() || rateNum == null) {
                    missing += "interest_rate"
                } else {
                    if (rateNum.signum() > 0 && e.ratePeriod == null) missing += "interest_period"
                    if (e.ratePeriod == InterestRatePeriod.CUSTOM && e.customPeriodDays == null) missing += "custom_period_days"
                }
                if (e.interestType == InterestCalculationType.COMPOUND && e.compounding == null) missing += "compounding"
                val effectiveType = if (e.maturityDate != null) LoanType.FIXED_TERM else e.loanType
                if (effectiveType == null && e.principalPaise != null && e.rate != null) missing += "loan_type"
                if (effectiveType == LoanType.FIXED_TERM && e.maturityDate == null) missing += "maturity_date"
            }
            IntentType.EDIT_LOAN -> {
                if (!hasBorrower && !hasLoan) missing += "borrower_name"
                val anyChange = e.principalPaise != null || e.amountPaise != null || e.rate != null || e.ratePeriod != null || e.maturityDate != null || e.loanType != null || e.interestType != null
                if (!anyChange) missing += "changed_field"
            }
            IntentType.RECORD_REPAYMENT -> {
                if (!hasBorrower && !hasLoan) missing += "borrower_name"
                if (e.amountPaise == null && e.principalPaise == null) missing += "amount"
            }
            IntentType.SIMULATE_REPAYMENT -> {
                if (!hasBorrower && !hasLoan) missing += "borrower_name"
                if (e.amountPaise == null && e.principalPaise == null) missing += "amount"
                if (e.date == null) missing += "date"
            }
            IntentType.GET_OUTSTANDING_BALANCE,
            IntentType.GET_INTEREST_SUMMARY,
            IntentType.GET_OVERDUE_LOANS,
            IntentType.GET_TOTAL_LENT,
            IntentType.GET_MONTHLY_SUMMARY,
            IntentType.GENERAL_QUESTION,
            IntentType.CLARIFICATION_REQUIRED,
            IntentType.UNKNOWN_INTENT -> Unit
        }
        return missing
    }
}

