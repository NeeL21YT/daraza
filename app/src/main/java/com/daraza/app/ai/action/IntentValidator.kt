package com.daraza.app.ai.action

import com.daraza.app.ai.intent.Entities
import com.daraza.app.ai.intent.EntityExtractor
import com.daraza.app.ai.intent.GrammaticalRoleAnalyzer
import com.daraza.app.ai.intent.IntentType
import com.daraza.app.ai.intent.Interpretation
import com.daraza.app.ai.query.LedgerQuery
import com.daraza.app.domain.IdGenerator
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.LoanType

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
 * Compatibility facade over [NluValidator]. Preserves the historical [IntentValidator] constructor and API
 * while delegating extraction, grammatical-role analysis, borrower resolution, context management, and
 * schema-driven validation to the modular NLU components.
 */
class IntentValidator(
    ledger: LedgerGateway,
    ids: IdGenerator = IdGenerator.Uuid,
    isHindi: suspend () -> Boolean = { false },
) {
    val nlu: NluValidator = NluValidator(ledger, ids, isHindi)

    suspend fun validate(
        interpretation: Interpretation,
        userText: String = "",
        priorUserText: String = "",
        priorConversation: List<String> = emptyList(),
        pendingProposal: ProposedAction? = null,
        fromChoice: Boolean = false,
        preExtracted: PreExtractedSignals? = null,
        forceHindi: Boolean? = null,
    ): Understanding = nlu.validate(
        interpretation = interpretation,
        userText = userText,
        priorUserText = priorUserText,
        priorConversation = priorConversation,
        pendingProposal = pendingProposal,
        fromChoice = fromChoice,
        preExtracted = preExtracted,
        forceHindi = forceHindi,
    )

    suspend fun validateStructured(
        interpretation: Interpretation,
        userText: String = "",
        priorUserText: String = "",
        priorConversation: List<String> = emptyList(),
        pendingProposal: ProposedAction? = null,
        fromChoice: Boolean = false,
        preExtracted: PreExtractedSignals? = null,
        forceHindi: Boolean? = null,
    ): NluValidationResult = nlu.validateStructured(
        interpretation = interpretation,
        userText = userText,
        priorUserText = priorUserText,
        priorConversation = priorConversation,
        pendingProposal = pendingProposal,
        fromChoice = fromChoice,
        preExtracted = preExtracted,
        forceHindi = forceHindi,
    )

    companion object {
        /** Sentinel for "the user chose to add a new borrower". */
        const val NEW_BORROWER = "new"
        /** Sentinel for "the user explicitly chose to create a new loan rather than edit an existing one". */
        const val NEW_LOAN = "new_loan"
        /** Sentinel for updating the active unconfirmed pending proposal in place. */
        const val UPDATE_PENDING = "update_pending"

        internal fun looksLikeCreateLoanStatement(text: String): Boolean =
            GrammaticalRoleAnalyzer.looksLikeCreateLoanStatement(text)

        internal fun stripSpeakerWords(name: String): String =
            EntityExtractor.stripSpeakerWords(name)

        internal fun extractExplicitRupeesPaise(rawText: String): Long? =
            EntityExtractor.extractExplicitRupeesPaise(rawText)
    }
}

/** Rebuilds an interpretation from a proposal so the user can edit a field and have everything re-validated from scratch. */
fun ProposedAction.toInterpretation(): Interpretation = when (this) {
    is AddBorrowerAction -> Interpretation(IntentType.ADD_BORROWER, Entities(borrowerName = name, phoneNumber = phoneNumber))
    is CreateLoanAction -> Interpretation(
        IntentType.CREATE_LOAN,
        Entities(
            borrowerName = borrowerName, principalPaise = principalPaise, rate = rate, ratePeriod = ratePeriod, customPeriodDays = customPeriodDays,
            interestType = calculationType, compounding = compounding.takeIf { it != CompoundingFrequency.NONE }, loanType = loanType, date = lendingDate, maturityDate = maturityDate,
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
            loanType = if (clearMaturityDate) LoanType.OPEN_ENDED else if (newMaturityDate != null) LoanType.FIXED_TERM else currentLoanType,
            maturityDate = if (clearMaturityDate) null else newMaturityDate ?: currentMaturityDate,
            date = rateEffectiveDate,
        ),
        resolvedBorrowerId = borrowerId,
        resolvedLoanId = loanId,
    )
    is RecordRepaymentAction -> Interpretation(IntentType.RECORD_REPAYMENT, Entities(borrowerName = borrowerName, amountPaise = amountPaise, date = date, interestBasis = principalBasis), resolvedLoanId = loanId)
}
