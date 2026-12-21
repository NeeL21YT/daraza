package com.daraza.app.ai.action

import com.daraza.app.ai.AiStrings
import com.daraza.app.ai.intent.Entities
import com.daraza.app.ai.intent.Interpretation
import com.daraza.app.ai.intent.IntentType
import com.daraza.app.ai.intent.QueryFocus
import com.daraza.app.ai.intent.TimePeriod
import com.daraza.app.ai.query.InterestUnit
import com.daraza.app.ai.query.LedgerQuery
import com.daraza.app.ai.query.rateLabel
import com.daraza.app.domain.IdGenerator
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.error.getOrNull
import com.daraza.app.domain.finance.LoanBalanceCalculator
import com.daraza.app.domain.finance.LoanEstimator
import com.daraza.app.domain.finance.LoanSnapshot
import com.daraza.app.domain.model.BorrowerSummary
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.InterestPrincipalBasis
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.Loan
import com.daraza.app.domain.model.LoanStatus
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

    suspend fun validate(
        interpretation: Interpretation,
        userText: String = "",
        priorUserText: String = "",
        priorConversation: List<String> = emptyList(),
        pendingProposal: ProposedAction? = null,
        fromChoice: Boolean = false,
    ): Understanding {
        val hi = isHindi()
        // A model (especially a small local one) may copy a name from its own examples. A name nobody said is never trusted.
        val i = if (fromChoice) interpretation else dropInventedName(interpretation, userText, priorConversation.ifEmpty { listOf(priorUserText) })
        val e = i.entities
        if ("currency" in e.invalidFields) {
            return Understanding.Reject(AiStrings.tr(hi, "Daraza keeps records in Indian rupees (₹) only.", "Daraza केवल भारतीय रुपये (₹) में हिसाब रखता है।"))
        }
        val activeUserText = if (fromChoice) "" else userText
        val activePriorUserText = if (fromChoice) "" else priorUserText
        val recentTurns = if (fromChoice) emptyList() else priorConversation.ifEmpty { listOfNotNull(priorUserText.takeIf { it.isNotBlank() }) }
        if (!fromChoice && pendingProposal != null && activeUserText.isNotBlank()) {
            handlePendingProposalTurn(i, activeUserText, recentTurns, pendingProposal, hi)?.let { return it }
        }
        if (!fromChoice &&
            (looksLikeCreateLoanStatement(activeUserText) || isContinuingCreateLoanConversation(activeUserText, recentTurns)) &&
            !looksLikeEditRequest(activeUserText) &&
            i.intent != IntentType.EDIT_LOAN &&
            i.intent != IntentType.ADD_BORROWER
        ) {
            return createLoanWithContext(i, activeUserText, recentTurns, pendingProposal, hi)
        }
        if (!fromChoice && activeUserText.isNotBlank() && !i.intent.changesData &&
            !looksLikeCreateLoanStatement(activeUserText) && !hasNewLoanCue(activeUserText) && !looksLikeEditRequest(activeUserText) &&
            !looksLikeHypotheticalRepayment(activeUserText)
        ) {
            interestRateUnit(activeUserText, activePriorUserText)?.let { unit ->
                return interestRateQuery(i, unit, activeUserText, activePriorUserText, hi)
            }
        }
        val priorWhatIf = !fromChoice && isContinuingWhatIfConversation(activeUserText, recentTurns)
        if (!fromChoice &&
            (i.intent == IntentType.SIMULATE_REPAYMENT || looksLikeHypotheticalRepayment(activeUserText) || priorWhatIf) &&
            !hasNewLoanCue(activeUserText) && !looksLikeCreateLoanStatement(activeUserText) && !looksLikeEditRequest(activeUserText)
        ) {
            return simulateRepayment(i, activeUserText, recentTurns, hi)
        }
        val continuingRepayment = !fromChoice && isContinuingRepaymentConversation(activeUserText, recentTurns)
        if (!fromChoice &&
            (looksLikeExplicitRepaymentStatement(activeUserText) || continuingRepayment) &&
            !hasNewLoanCue(activeUserText) && !looksLikeCreateLoanStatement(activeUserText) && !looksLikeEditRequest(activeUserText) &&
            !looksLikeInterestQuery(activeUserText) && !looksLikeLoanDetailsQuery(activeUserText) && !looksLikeBalanceQuery(activeUserText)
        ) {
            return recordRepayment(i, activeUserText, recentTurns, hi)
        }
        val followUp = !fromChoice && (looksLikeFollowUpQuery(activeUserText, activePriorUserText) || looksLikeSingleBorrowerCorrection(i, activeUserText, activePriorUserText))
        val carriedInterest = followUp && looksLikeInterestQuery(activePriorUserText) && !looksLikeNonInterestSwitch(activeUserText)
        if (!fromChoice && (i.intent == IntentType.CLARIFICATION_REQUIRED || i.intent == IntentType.UNKNOWN_INTENT || i.intent == IntentType.GENERAL_QUESTION) && followUp) {
            val asOf = resolveQueryAsOfDate(i, activeUserText, activePriorUserText)
            if (carriedInterest || looksLikeInterestQuery(activeUserText)) {
                return interestSummaryQuery(i, activeUserText, activePriorUserText, hi)
            }
            if (asOf != null) {
                return outstandingQuery(i, activeUserText, activePriorUserText, asOf, hi)
            }
        }
        if (!fromChoice && (i.intent == IntentType.CLARIFICATION_REQUIRED || i.intent == IntentType.UNKNOWN_INTENT || i.intent == IntentType.GENERAL_QUESTION) && activeUserText.isNotBlank()) {
            redirectUnclassifiedBorrowerQuery(i, activeUserText, activePriorUserText, followUp, carriedInterest, hi)?.let { return it }
        }
        return when (i.intent) {
            IntentType.GENERAL_QUESTION, IntentType.UNKNOWN_INTENT -> handleGeneralOrUnclear(i, activeUserText, clarify = false, hi = hi)
            IntentType.CLARIFICATION_REQUIRED -> handleGeneralOrUnclear(i, activeUserText, clarify = true, hi = hi)
            IntentType.ADD_BORROWER -> addBorrower(i, hi)
            IntentType.CREATE_LOAN -> createLoanWithContext(i, activeUserText, recentTurns, pendingProposal, hi)
            IntentType.EDIT_LOAN -> editLoan(i, activeUserText, hi)
            IntentType.RECORD_REPAYMENT -> recordRepayment(i, activeUserText, recentTurns, hi)
            IntentType.SIMULATE_REPAYMENT -> simulateRepayment(i, activeUserText, recentTurns, hi)
            IntentType.GET_TOTAL_LENT -> {
                val asOf = resolveQueryAsOfDate(i, activeUserText, activePriorUserText)
                when {
                    looksLikeInterestQuery(activeUserText) || carriedInterest -> interestSummaryQuery(i, activeUserText, activePriorUserText, hi)
                    !hasAllLoansCue(activeUserText) -> routeBorrowerOrDefault(i, activeUserText, activePriorUserText, followUp, hi, asOf) { Understanding.Query(LedgerQuery.TotalLent) }
                    asOf != null && asOf.isAfter(ledger.today) -> outstandingQuery(i, activeUserText, activePriorUserText, asOf, hi)
                    else -> Understanding.Query(LedgerQuery.TotalLent)
                }
            }
            IntentType.GET_OVERDUE_LOANS -> Understanding.Query(LedgerQuery.Overdue)
            IntentType.GET_OUTSTANDING_BALANCE -> {
                if (carriedInterest) {
                    interestSummaryQuery(i, activeUserText, activePriorUserText, hi)
                } else {
                    val asOf = resolveQueryAsOfDate(i, activeUserText, activePriorUserText)
                    when (val target = resolveQueryScope(i, activeUserText, activePriorUserText, allowCarryover = followUp)) {
                        is QueryTarget.Multiple -> Understanding.Query(LedgerQuery.Outstanding(null, asOf, borrowerIds = target.borrowerIds))
                        is QueryTarget.Single -> withBorrower(target.interpretation, mutating = false, hi = hi, userText = activeUserText) {
                            if (looksLikeLoanDetailsQuery(activeUserText) && resolveTextDate(activeUserText, activePriorUserText) == null) {
                                Understanding.Query(LedgerQuery.LoanDetails(it.borrower.id))
                            } else {
                                Understanding.Query(LedgerQuery.Outstanding(it.borrower.id, asOf))
                            }
                        }
                        QueryTarget.Portfolio -> if (e.focus == QueryFocus.TOP_BORROWER) Understanding.Query(LedgerQuery.TopBorrowers) else Understanding.Query(LedgerQuery.Outstanding(null, asOf))
                    }
                }
            }
            IntentType.GET_BORROWER_DETAILS -> when {
                looksLikeInterestQuery(activeUserText) || carriedInterest -> interestSummaryQuery(i, activeUserText, activePriorUserText, hi)
                else -> {
                    val explicitDate = resolveTextDate(activeUserText, activePriorUserText)
                    if (explicitDate != null && !looksLikeLoanDetailsQuery(activeUserText)) {
                        outstandingQuery(i, activeUserText, activePriorUserText, explicitDate, hi)
                    } else {
                        when (val target = resolveQueryScope(i, activeUserText, activePriorUserText, allowCarryover = followUp)) {
                            is QueryTarget.Single -> withBorrower(target.interpretation, mutating = false, hi = hi, userText = activeUserText) { Understanding.Query(borrowerQueryForText(it.borrower.id, activeUserText, preferLoans = looksLikeLoanDetailsQuery(activeUserText))) }
                            is QueryTarget.Multiple -> Understanding.Query(LedgerQuery.Outstanding(null, explicitDate, borrowerIds = target.borrowerIds))
                            QueryTarget.Portfolio -> when {
                                e.focus == QueryFocus.ACTIVE_BORROWER_COUNT -> Understanding.Query(LedgerQuery.ActiveBorrowerCount)
                                resolveQueryAsOfDate(i, activeUserText, activePriorUserText) != null -> outstandingQuery(i, activeUserText, activePriorUserText, resolveQueryAsOfDate(i, activeUserText, activePriorUserText), hi)
                                else -> ask(i, "borrower_name", AiStrings.tr(hi, "Which borrower would you like to know about?", "आप किस उधारकर्ता के बारे में जानना चाहते हैं?"))
                            }
                        }
                    }
                }
            }
            IntentType.GET_LOAN_DETAILS -> when {
                looksLikeInterestQuery(activeUserText) || carriedInterest -> interestSummaryQuery(i, activeUserText, activePriorUserText, hi)
                resolveTextDate(activeUserText, activePriorUserText) != null && !looksLikeLoanDetailsQuery(activeUserText) ->
                    outstandingQuery(i, activeUserText, activePriorUserText, resolveTextDate(activeUserText, activePriorUserText), hi)
                else -> when (val target = resolveQueryScope(i, activeUserText, activePriorUserText, allowCarryover = followUp)) {
                    is QueryTarget.Single -> withBorrower(target.interpretation, mutating = false, hi = hi, userText = activeUserText) { Understanding.Query(LedgerQuery.LoanDetails(it.borrower.id)) }
                    is QueryTarget.Multiple -> Understanding.Query(LedgerQuery.Outstanding(null, resolveQueryAsOfDate(i, activeUserText, activePriorUserText), borrowerIds = target.borrowerIds))
                    QueryTarget.Portfolio -> ask(i, "borrower_name", AiStrings.tr(hi, "Which borrower do you mean?", "आप किस उधारकर्ता की बात कर रहे हैं?"))
                }
            }
            IntentType.GET_REPAYMENT_HISTORY -> {
                val recovered = recoverExplicitBorrower(i, activeUserText)
                needsBorrower(recovered, hi, activeUserText) { Understanding.Query(LedgerQuery.RepaymentHistory(it.borrower.id)) }
            }
            IntentType.GET_INTEREST_SUMMARY -> interestSummaryQuery(i, activeUserText, activePriorUserText, hi)
            IntentType.GET_MONTHLY_SUMMARY -> {
                val explicitDate = resolveTextDate(activeUserText, activePriorUserText)
                val asOf = resolveQueryAsOfDate(i, activeUserText, activePriorUserText)
                when {
                    looksLikeInterestQuery(activeUserText) || carriedInterest -> interestSummaryQuery(i, activeUserText, activePriorUserText, hi)
                    !hasAllLoansCue(activeUserText) && !looksLikeExplicitMonthSummary(activeUserText) && resolveQueryScope(i, activeUserText, activePriorUserText, allowCarryover = followUp) !is QueryTarget.Portfolio ->
                        routeBorrowerOrDefault(i, activeUserText, activePriorUserText, followUp, hi, explicitDate ?: asOf, defaultToLoans = true) {
                            Understanding.Query(LedgerQuery.Monthly(YearMonth.from(ledger.today)))
                        }
                    asOf != null && asOf.isAfter(ledger.today) -> outstandingQuery(i, activeUserText, activePriorUserText, asOf, hi)
                    else -> {
                        val month = e.month?.let { runCatching { YearMonth.parse(it) }.getOrNull() }
                            ?: resolveTextDate(activeUserText, activePriorUserText)?.let(YearMonth::from)
                            ?: when (e.timePeriod) { TimePeriod.LAST_MONTH -> YearMonth.from(ledger.today).minusMonths(1); else -> YearMonth.from(ledger.today) }
                        Understanding.Query(LedgerQuery.Monthly(month))
                    }
                }
            }
            IntentType.EXPLAIN_INTEREST -> {
                val asOf = resolveQueryAsOfDate(i, activeUserText, activePriorUserText)
                if (asOf != null && asOf.isAfter(ledger.today)) {
                    interestSummaryQuery(i, activeUserText, activePriorUserText, hi)
                } else {
                    needsBorrower(i, hi, activeUserText) { bs -> chooseLoan(i, bs, open = false, hi = hi) { Understanding.Query(LedgerQuery.ExplainInterest(it.loan.id)) } }
                }
            }
        }
    }

    private sealed interface QueryTarget {
        data object Portfolio : QueryTarget
        data class Single(val interpretation: Interpretation) : QueryTarget
        data class Multiple(val borrowerIds: List<String>) : QueryTarget
    }

    /** True when [name] (as a model wrote it) was actually said in [text], allowing spelling variants. */
    private fun nameAppearsIn(text: String, name: String): Boolean {
        if (text.isBlank()) return false
        if (NameMatcher.mentionsBorrower(text, name)) return true
        val words = NameMatcher.normalize(text).split(' ').filter { it.isNotBlank() }
        return NameMatcher.normalize(name).split(' ').filter { it.length >= 3 }.any { nw ->
            nw in words || (nw.length >= 4 && words.any { w -> w.length >= 4 && NameMatcher.phoneticKey(w) == NameMatcher.phoneticKey(nw) })
        }
    }

    /**
     * Removes a borrower name the model made up. Kept when the user (or the conversation) said it, or when it is a real borrower
     * in the ledger. Cross-script spellings (Devanagari text, Latin name) are compared by sound. Dropping it only
     * makes Daraza ask who is meant; it never guesses.
     */
    private suspend fun dropInventedName(i: Interpretation, userText: String, conversation: List<String>): Interpretation {
        val name = i.entities.borrowerName?.trim()?.takeIf { it.isNotEmpty() } ?: return i
        if (i.resolvedBorrowerId != null || userText.isBlank()) return i
        val heard = (listOf(userText) + conversation).filter { it.isNotBlank() }
        if (heard.any { nameAppearsIn(it, name) }) return i
        val inLedger = ledger.portfolio().borrowers.any { b ->
            !b.borrower.isArchived && (NameMatcher.normalize(b.borrower.name) == NameMatcher.normalize(name) || NameMatcher.mentionsBorrower(name, b.borrower.name))
        }
        return if (inLedger) i else i.copy(entities = i.entities.copy(borrowerName = null))
    }

    /** "Per day / per month / per year" asked about interest earned, in English, Hinglish or Hindi. Null when it is not that question. */
    private fun interestRateUnit(text: String, priorText: String): InterestUnit? {
        // "what is the interest RATE per month" asks for the rate itself, not for the earnings.
        if (RATE_WORD.containsMatchIn(text) || RATE_WORD_HINDI.any { text.contains(it) }) return null
        val unit = rateUnitIn(text) ?: return carriedRateUnit(text, priorText)
        val interestish = looksLikeInterestQuery(text) || looksLikeEarningQuery(text)
        val shortFollowUp = priorText.isNotBlank() && text.trim().split(Regex("\\s+")).size <= 8 &&
            (looksLikeInterestQuery(priorText) || looksLikeEarningQuery(priorText))
        return unit.takeIf { interestish || shortFollowUp }
    }

    /**
     * "what about Rahul" / "and Amit?" / "aur Rahul?" right after a per-day (or month, year) interest question means the same
     * question for someone else. Without this a small model reads it as a what-if repayment.
     */
    private fun carriedRateUnit(text: String, priorText: String): InterestUnit? {
        if (text.isBlank() || priorText.isBlank()) return null
        if (looksLikeHypotheticalRepayment(text) || looksLikeExplicitRepaymentStatement(text) || hasNewLoanCue(text)) return null
        val priorUnit = rateUnitIn(priorText) ?: return null
        if (!(looksLikeInterestQuery(priorText) || looksLikeEarningQuery(priorText))) return null
        val words = text.trim().split(Regex("\\s+")).size
        return priorUnit.takeIf { words <= 5 && FOLLOW_UP_PREFIX_CUE.containsMatchIn(text.trim()) }
    }

    private suspend fun interestRateQuery(i: Interpretation, unit: InterestUnit, userText: String, priorUserText: String, hi: Boolean): Understanding {
        val carry = looksLikeFollowUpQuery(userText, priorUserText) ||
            (userText.trim().split(Regex("\\s+")).size <= 8 && !hasAllLoansCue(userText) && !looksLikePortfolioQuery(userText))
        return when (val target = resolveQueryScope(i, userText, priorUserText, allowCarryover = carry)) {
            is QueryTarget.Multiple -> Understanding.Query(LedgerQuery.InterestRate(unit, null, target.borrowerIds))
            is QueryTarget.Single -> withBorrower(target.interpretation, mutating = false, hi = hi, userText = userText) { Understanding.Query(LedgerQuery.InterestRate(unit, it.borrower.id)) }
            QueryTarget.Portfolio -> Understanding.Query(LedgerQuery.InterestRate(unit))
        }
    }

    private suspend fun interestSummaryQuery(i: Interpretation, userText: String, priorUserText: String, hi: Boolean): Understanding {
        val followUp = looksLikeFollowUpQuery(userText, priorUserText) || looksLikeSingleBorrowerCorrection(i, userText, priorUserText)
        val asOf = resolveQueryAsOfDate(i, userText, priorUserText) ?: if (followUp) resolveTextDate(priorUserText) else null
        val period = i.entities.timePeriod ?: TimePeriod.ALL_TIME
        return when (val target = resolveQueryScope(i, userText, priorUserText, allowCarryover = followUp)) {
            is QueryTarget.Multiple -> Understanding.Query(LedgerQuery.Interest(period, borrowerId = null, asOfDate = asOf, borrowerIds = target.borrowerIds))
            is QueryTarget.Single -> withBorrower(target.interpretation, mutating = false, hi = hi, userText = userText) { Understanding.Query(LedgerQuery.Interest(period, it.borrower.id, asOf)) }
            QueryTarget.Portfolio -> Understanding.Query(LedgerQuery.Interest(period, borrowerId = null, asOfDate = asOf))
        }
    }

    private suspend fun outstandingQuery(i: Interpretation, userText: String, priorUserText: String, asOf: LocalDate?, hi: Boolean): Understanding {
        val followUp = looksLikeFollowUpQuery(userText, priorUserText) || looksLikeSingleBorrowerCorrection(i, userText, priorUserText)
        val resolvedDate = asOf ?: if (followUp) resolveTextDate(priorUserText) else null
        return when (val target = resolveQueryScope(i, userText, priorUserText, allowCarryover = followUp)) {
            is QueryTarget.Multiple -> Understanding.Query(LedgerQuery.Outstanding(null, resolvedDate, borrowerIds = target.borrowerIds))
            is QueryTarget.Single -> withBorrower(target.interpretation, mutating = false, hi = hi, userText = userText) { Understanding.Query(LedgerQuery.Outstanding(it.borrower.id, resolvedDate)) }
            QueryTarget.Portfolio -> Understanding.Query(LedgerQuery.Outstanding(null, resolvedDate))
        }
    }

    private suspend fun resolveQueryScope(
        i: Interpretation,
        userText: String,
        priorUserText: String,
        allowCarryover: Boolean,
    ): QueryTarget {
        val explicitMulti = explicitMultipleBorrowerIds(userText, i.entities.borrowerName)
        if (explicitMulti.size >= 2) return QueryTarget.Multiple(explicitMulti)
        val stripped = stripPortfolioCarryover(i, userText)
        // If userText explicitly names a different active borrower than stale LLM entity (e.g. replying "Laxmi" after "Lakshmi"), trust userText.
        val clearedIfCorrection = overrideStaleUnmatchedBorrower(stripped, userText)
        val fromCurrent = recoverExplicitBorrower(clearedIfCorrection, userText)
        if (fromCurrent.entities.borrowerName != null || fromCurrent.resolvedBorrowerId != null) return QueryTarget.Single(fromCurrent)
        if (!allowCarryover || priorUserText.isBlank()) return QueryTarget.Portfolio
        if (ALL_LOANS_CUE.containsMatchIn(userText) || ALL_LOANS_HINDI.any { userText.contains(it) }) return QueryTarget.Portfolio
        val priorMulti = explicitMultipleBorrowerIds(priorUserText, null)
        if (priorMulti.size >= 2) return QueryTarget.Multiple(priorMulti)
        val fromPrior = recoverExplicitBorrower(fromCurrent, priorUserText)
        return if (fromPrior.entities.borrowerName != null || fromPrior.resolvedBorrowerId != null) QueryTarget.Single(fromPrior) else QueryTarget.Portfolio
    }

    private suspend fun overrideStaleUnmatchedBorrower(i: Interpretation, userText: String): Interpretation {
        val entityName = i.entities.borrowerName?.trim().takeIf { !it.isNullOrEmpty() } ?: return i
        if (userText.isBlank() || NameMatcher.mentionsBorrower(userText, entityName)) return i
        val active = ledger.portfolio().borrowers.filter { !it.borrower.isArchived }
        val textWords = NameMatcher.normalize(userText).split(' ').filter { it.length >= 3 }.toSet()
        val userMentionsReal = active.any { b ->
            NameMatcher.normalize(b.borrower.name).split(' ').filter { it.length >= 3 }.any { bw ->
                bw in textWords || (bw.length >= 4 && textWords.any { tw -> tw.length >= 4 && NameMatcher.phoneticKey(tw) == NameMatcher.phoneticKey(bw) })
            }
        }
        return if (userMentionsReal) i.copy(entities = i.entities.copy(borrowerName = null), resolvedBorrowerId = null) else i
    }

    private suspend fun looksLikeSingleBorrowerCorrection(i: Interpretation, userText: String, priorUserText: String): Boolean {
        if (priorUserText.isBlank() || userText.isBlank()) return false
        val words = userText.trim().split(Regex("\\s+"))
        if (words.size > 4 || hasNewLoanCue(userText) || looksLikeEditRequest(userText)) return false
        if (i.resolvedBorrowerId != null) return true
        val active = ledger.portfolio().borrowers.filter { !it.borrower.isArchived }
        val textWords = NameMatcher.normalize(userText).split(' ').filter { it.length >= 3 }.toSet()
        return active.any { b ->
            NameMatcher.normalize(b.borrower.name).split(' ').filter { it.length >= 3 }.any { it in textWords }
        }
    }

    private suspend fun explicitMultipleBorrowerIds(userText: String, entityBorrowerName: String?): List<String> {
        val combined = listOf(userText, entityBorrowerName.orEmpty()).filter { it.isNotBlank() }.joinToString(" ")
        if (combined.isBlank()) return emptyList()
        val normCombined = NameMatcher.normalize(combined)
        val availableWords = normCombined.split(' ').filter { it.length >= 3 }.toMutableSet()
        val hasDevanagari = combined.any { it in '\u0900'..'\u097F' }
        val active = ledger.portfolio().borrowers
            .filter { !it.borrower.isArchived }
            .sortedByDescending { NameMatcher.normalize(it.borrower.name).length }

        val tokenToIds = LinkedHashMap<String, MutableList<String>>()
        val matchedIds = HashSet<String>()
        for (b in active) {
            val normName = NameMatcher.normalize(b.borrower.name)
            if (normName.isNotBlank() && Regex("""\b${Regex.escape(normName)}\b""").containsMatchIn(normCombined)) {
                tokenToIds.getOrPut(normName) { ArrayList() }.add(b.borrower.id)
                matchedIds += b.borrower.id
                availableWords.removeAll(normName.split(' ').toSet())
            }
        }
        for (b in active) {
            if (b.borrower.id in matchedIds) continue
            val normName = NameMatcher.normalize(b.borrower.name)
            val nameWords = normName.split(' ').filter { it.length >= 3 }
            val matchedWord = nameWords.firstOrNull { it in availableWords }
            val key = when {
                matchedWord != null -> matchedWord
                hasDevanagari && NameMatcher.mentionsBorrower(combined, b.borrower.name) -> normName
                else -> null
            } ?: continue
            tokenToIds.getOrPut(key) { ArrayList() }.add(b.borrower.id)
        }
        val unique = tokenToIds.values.mapNotNull { it.singleOrNull() }.distinct()
        return if (unique.size >= 2) unique else emptyList()
    }

    /** Recovers an explicitly named active borrower if a small local model omitted borrower_name on a redirected query. */
    private suspend fun recoverExplicitBorrower(i: Interpretation, userText: String): Interpretation {
        if (i.entities.borrowerName != null || i.resolvedBorrowerId != null || userText.isBlank()) return i
        if (ALL_LOANS_CUE.containsMatchIn(userText) || ALL_LOANS_HINDI.any { userText.contains(it) }) return i
        val active = ledger.portfolio().borrowers.filter { !it.borrower.isArchived }
        val textWords = NameMatcher.normalize(userText).split(' ').toSet()
        val matched = active.filter { b ->
            val nameWords = NameMatcher.normalize(b.borrower.name).split(' ').filter { it.length >= 3 }
            nameWords.any { it in textWords } ||
                (userText.any { it in '\u0900'..'\u097F' } && NameMatcher.mentionsBorrower(userText, b.borrower.name))
        }
        return when {
            matched.size == 1 -> i.copy(resolvedBorrowerId = matched.single().borrower.id)
            matched.size > 1 -> {
                val token = matched.firstNotNullOfOrNull { b ->
                    NameMatcher.normalize(b.borrower.name).split(' ').firstOrNull { it.length >= 3 && it in textWords }
                }
                if (token != null) i.copy(entities = i.entities.copy(borrowerName = token)) else i
            }
            else -> {
                // Phonetic word match (e.g. ASR transcribed "Laxmi" as "Lakshmi"): keep the spoken word so withBorrower asks "Did you mean Laxmi?".
                val phoneticToken = userText.trim().split(Regex("\\s+")).firstOrNull { rawWord ->
                    val cleaned = NameMatcher.normalize(rawWord)
                    cleaned.length >= 4 && active.any { b ->
                        NameMatcher.normalize(b.borrower.name).split(' ').any { bw -> bw.length >= 4 && NameMatcher.phoneticKey(cleaned) == NameMatcher.phoneticKey(bw) }
                    }
                }?.let { NameMatcher.normalize(it).replaceFirstChar { ch -> ch.uppercase() } }
                if (phoneticToken != null) i.copy(entities = i.entities.copy(borrowerName = phoneticToken)) else i
            }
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

    private suspend fun routeBorrowerOrDefault(
        i: Interpretation,
        userText: String,
        priorUserText: String,
        followUp: Boolean,
        hi: Boolean,
        asOf: LocalDate?,
        defaultToLoans: Boolean = false,
        onPortfolio: () -> Understanding,
    ): Understanding {
        val explicitDate = resolveTextDate(userText, priorUserText)
        return when (val target = resolveQueryScope(i, userText, priorUserText, allowCarryover = followUp)) {
            is QueryTarget.Multiple -> Understanding.Query(LedgerQuery.Outstanding(null, explicitDate ?: asOf, borrowerIds = target.borrowerIds))
            is QueryTarget.Single -> withBorrower(target.interpretation, mutating = false, hi = hi, userText = userText) { bs ->
                Understanding.Query(borrowerQueryForText(bs.borrower.id, userText, preferLoans = defaultToLoans))
            }
            QueryTarget.Portfolio -> if (asOf != null && asOf.isAfter(ledger.today)) {
                outstandingQuery(i, userText, priorUserText, asOf, hi)
            } else {
                onPortfolio()
            }
        }
    }

    private suspend fun redirectUnclassifiedBorrowerQuery(
        i: Interpretation,
        userText: String,
        priorUserText: String,
        followUp: Boolean,
        carriedInterest: Boolean,
        hi: Boolean,
    ): Understanding? {
        if (hasNewLoanCue(userText) || looksLikeEditRequest(userText)) return null
        val recovered = resolveQueryScope(i, userText, priorUserText, allowCarryover = followUp)
        val explicitDate = resolveTextDate(userText, priorUserText)
        if (recovered !is QueryTarget.Single && recovered !is QueryTarget.Multiple) return null
        return when {
            looksLikeInterestQuery(userText) || carriedInterest -> interestSummaryQuery(i, userText, priorUserText, hi)
            explicitDate != null && !looksLikeLoanDetailsQuery(userText) -> outstandingQuery(i, userText, priorUserText, explicitDate, hi)
            recovered is QueryTarget.Multiple -> Understanding.Query(LedgerQuery.Outstanding(null, explicitDate, borrowerIds = recovered.borrowerIds))
            recovered is QueryTarget.Single && (looksLikeLoanDetailsQuery(userText) || looksLikeRepaymentHistoryQuery(userText) || looksLikeBalanceQuery(userText)) ->
                withBorrower(recovered.interpretation, mutating = false, hi = hi, userText = userText) { bs ->
                    Understanding.Query(
                        when {
                            looksLikeLoanDetailsQuery(userText) -> LedgerQuery.LoanDetails(bs.borrower.id)
                            looksLikeRepaymentHistoryQuery(userText) -> LedgerQuery.RepaymentHistory(bs.borrower.id)
                            else -> LedgerQuery.Outstanding(bs.borrower.id, explicitDate)
                        },
                    )
                }
            else -> null
        }
    }

    private fun borrowerQueryForText(borrowerId: String, userText: String, preferLoans: Boolean = false): LedgerQuery = when {
        looksLikeRepaymentHistoryQuery(userText) -> LedgerQuery.RepaymentHistory(borrowerId)
        looksLikeLoanDetailsQuery(userText) -> LedgerQuery.LoanDetails(borrowerId)
        looksLikeBalanceQuery(userText) -> LedgerQuery.Outstanding(borrowerId, null)
        preferLoans -> LedgerQuery.LoanDetails(borrowerId)
        else -> LedgerQuery.BorrowerDetails(borrowerId)
    }

    private fun resolveQueryAsOfDate(i: Interpretation, userText: String, priorUserText: String = ""): LocalDate? {
        resolveTextDate(userText, priorUserText)?.let { return it }
        i.entities.date?.let { raw -> runCatching { LocalDate.parse(raw) }.getOrNull()?.let { return it } }
        i.entities.month?.let { raw -> runCatching { YearMonth.parse(raw).atEndOfMonth() }.getOrNull()?.let { return it } }
        return null
    }

    private fun resolveTextDate(userText: String, priorUserText: String = ""): LocalDate? {
        if (userText.isBlank()) return null

        ISO_DATE_IN_TEXT.find(userText)?.let { m ->
            runCatching { LocalDate.parse(m.value) }.getOrNull()?.let { return it }
        }
        MONTH_YEAR_IN_TEXT.find(userText)?.let { m ->
            val rawDay = m.groupValues[1]
            val day = parseDayToken(rawDay)
            val month = parseMonthName(m.groupValues[2])
            val year = m.groupValues[3].toIntOrNull()
            if (month != null && year != null) {
                return if (rawDay.isNotBlank()) {
                    day?.let { runCatching { LocalDate.of(year, month, it) }.getOrNull() }
                } else {
                    runCatching { YearMonth.of(year, month).atEndOfMonth() }.getOrNull()
                }
            }
        }
        HINDI_MONTH_YEAR_IN_TEXT.find(userText)?.let { m ->
            val day = m.groupValues[1].toIntOrNull()
            val month = parseHindiMonthName(m.groupValues[2])
            val year = m.groupValues[3].toIntOrNull()
            if (month != null && year != null) {
                return if (day != null) {
                    runCatching { LocalDate.of(year, month, day) }.getOrNull()
                } else {
                    runCatching { YearMonth.of(year, month).atEndOfMonth() }.getOrNull()
                }
            }
        }
        DAY_MONTH_WITHOUT_YEAR_IN_TEXT.find(userText)?.let { m ->
            val day = parseDayToken(m.groupValues[1])
            val month = parseMonthName(m.groupValues[2])
            if (day != null && month != null) {
                val inheritedYear = YEAR_IN_TEXT.find(priorUserText)?.value?.toIntOrNull()
                val year = inheritedYear ?: run {
                    val candidate = runCatching { LocalDate.of(ledger.today.year, month, day) }.getOrNull()
                    if (candidate != null && !candidate.isBefore(ledger.today)) ledger.today.year else ledger.today.year + 1
                }
                return runCatching { LocalDate.of(year, month, day) }.getOrNull()
            }
        }
        HINDI_DAY_MONTH_WITHOUT_YEAR_IN_TEXT.find(userText)?.let { m ->
            val day = m.groupValues[1].toIntOrNull()
            val month = parseHindiMonthName(m.groupValues[2])
            if (day != null && month != null) {
                val inheritedYear = YEAR_IN_TEXT.find(priorUserText)?.value?.toIntOrNull()
                val year = inheritedYear ?: run {
                    val candidate = runCatching { LocalDate.of(ledger.today.year, month, day) }.getOrNull()
                    if (candidate != null && !candidate.isBefore(ledger.today)) ledger.today.year else ledger.today.year + 1
                }
                return runCatching { LocalDate.of(year, month, day) }.getOrNull()
            }
        }
        MONTH_WITHOUT_YEAR_IN_TEXT.find(userText)?.let { m ->
            val month = parseMonthName(m.groupValues[1]) ?: parseHindiMonthName(m.groupValues[1])
            if (month != null) {
                val inheritedYear = YEAR_IN_TEXT.find(priorUserText)?.value?.toIntOrNull()
                val year = inheritedYear ?: run {
                    val candidate = YearMonth.of(ledger.today.year, month).atEndOfMonth()
                    if (!candidate.isBefore(ledger.today)) ledger.today.year else ledger.today.year + 1
                }
                return runCatching { YearMonth.of(year, month).atEndOfMonth() }.getOrNull()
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
        DURATION_LATER_IN_TEXT.find(userText)?.let { m ->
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

    private suspend fun createLoanWithContext(
        i: Interpretation,
        userText: String,
        recentTurns: List<String>,
        pendingProposal: ProposedAction?,
        hi: Boolean,
    ): Understanding {
        val merged = mergeCreateLoanContext(i, userText, recentTurns)
        return createLoan(merged, userText, pendingProposal, hi)
    }

    private suspend fun createLoan(
        i: Interpretation,
        userText: String,
        pendingProposal: ProposedAction? = null,
        hi: Boolean,
    ): Understanding {
        val e = i.entities
        val resolved = resolveBorrower(i, mutating = true, allowNew = true, hi = hi)
        if (resolved is Resolution.Stop) return resolved.understanding
        val borrowerId: String?; val borrowerName: String; val newName: String?
        val existingSummary: BorrowerSummary?
        when (resolved) {
            is Resolution.Existing -> { borrowerId = resolved.summary.borrower.id; borrowerName = resolved.summary.borrower.name; newName = null; existingSummary = resolved.summary }
            is Resolution.New -> { borrowerId = null; borrowerName = resolved.name; newName = resolved.name; existingSummary = null }
            is Resolution.Stop -> error("unreachable")
        }
        val today = ledger.today
        if (resolved is Resolution.Existing && i.resolvedLoanId != NEW_LOAN && !hasNewLoanCue(userText)) {
            maybeClarifyNewOrEditLoan(i, resolved.summary, borrowerName, userText, today, hi)?.let { return it }
        }
        // If an unconfirmed loan proposal already exists for the same borrower and the user sends another create statement, ask whether to update or create new.
        if (pendingProposal is CreateLoanAction &&
            NameMatcher.normalize(pendingProposal.borrowerName) == NameMatcher.normalize(borrowerName) &&
            i.resolvedLoanId != UPDATE_PENDING &&
            i.resolvedLoanId != NEW_LOAN &&
            userText.isNotBlank() &&
            looksLikeCreateLoanStatement(userText)
        ) {
            val basePending = pendingProposal.toInterpretation()
            val updatedEntities = basePending.entities.copy(
                principalPaise = e.principalPaise ?: basePending.entities.principalPaise,
                rate = e.rate ?: basePending.entities.rate,
                ratePeriod = e.ratePeriod ?: basePending.entities.ratePeriod,
                interestType = e.interestType ?: basePending.entities.interestType,
                compounding = e.compounding ?: basePending.entities.compounding,
                maturityDate = e.maturityDate ?: basePending.entities.maturityDate,
                loanType = when {
                    e.maturityDate != null || basePending.entities.maturityDate != null -> LoanType.FIXED_TERM
                    else -> e.loanType ?: basePending.entities.loanType
                },
            )
            return Understanding.Clarify(
                AiStrings.tr(
                    hi,
                    "You already have an unconfirmed loan proposal for $borrowerName (${Money.ofPaise(pendingProposal.principalPaise).formatInr()}). Should I update that proposal with these details or create a separate new loan?",
                    "$borrowerName के लिए पहले से एक लोन प्रस्ताव प्रतीक्षा में है (${Money.ofPaise(pendingProposal.principalPaise).formatInr()})। क्या आप इसी प्रस्ताव को अपडेट करना चाहते हैं या एक अलग नया लोन बनाना चाहते हैं?",
                ),
                listOf(
                    Choice(
                        AiStrings.tr(hi, "Update pending loan proposal", "मौजूदा प्रस्ताव अपडेट करें"),
                        i.copy(intent = IntentType.CREATE_LOAN, entities = updatedEntities, resolvedBorrowerId = borrowerId ?: NEW_BORROWER, resolvedLoanId = UPDATE_PENDING),
                    ),
                    Choice(
                        AiStrings.tr(hi, "Create a separate new loan", "अलग नया लोन बनाएँ"),
                        i.copy(intent = IntentType.CREATE_LOAN, resolvedBorrowerId = borrowerId ?: NEW_BORROWER, resolvedLoanId = NEW_LOAN),
                    ),
                ),
            )
        }

        val resolvedBorrowerToken = borrowerId ?: NEW_BORROWER
        val baseWithBorrower = i.copy(
            intent = IntentType.CREATE_LOAN,
            entities = e.copy(borrowerName = borrowerName),
            resolvedBorrowerId = resolvedBorrowerToken,
        )
        val who = borrowerName
        val principal = e.principalPaise
        if ("principal" in e.invalidFields || principal == null) {
            return ask(baseWithBorrower, "principal", AiStrings.tr(hi, "How much money would you like to lend $who?", "आप $who को कितना पैसा उधार देना चाहते हैं?"))
        }
        if (principal <= 0 || principal > LoanValidator.MAX_PRINCIPAL_PAISE) {
            return Understanding.Reject(AiStrings.tr(hi, "That loan amount isn't valid. Please give an amount greater than zero.", "लोन की यह राशि मान्य नहीं है। कृपया शून्य से अधिक राशि दर्ज करें।"))
        }
        if ("interest_rate" in e.invalidFields || e.rate == null) {
            return ask(
                baseWithBorrower,
                "interest_rate",
                AiStrings.tr(
                    hi,
                    "What interest rate should I use for $who's loan? You can say 0 for no interest.",
                    "$who के लोन पर क्या ब्याज दर रखनी है? बिना ब्याज के लिए 0 कह सकते हैं।",
                ),
            )
        }
        val rate = runCatching { BigDecimal(e.rate) }.getOrNull()
            ?: return Understanding.Reject(AiStrings.tr(hi, "That interest rate isn't valid.", "यह ब्याज दर मान्य नहीं है।"))
        val period = e.ratePeriod
        if (rate.signum() > 0 && period == null) {
            val rateStr = rate.stripTrailingZeros().toPlainString()
            val choices = listOf(
                InterestRatePeriod.MONTHLY to AiStrings.tr(hi, "$rateStr% per month", "$rateStr% प्रति माह"),
                InterestRatePeriod.YEARLY to AiStrings.tr(hi, "$rateStr% per year", "$rateStr% प्रति वर्ष"),
                InterestRatePeriod.WEEKLY to AiStrings.tr(hi, "$rateStr% per week", "$rateStr% प्रति सप्ताह"),
                InterestRatePeriod.DAILY to AiStrings.tr(hi, "$rateStr% per day", "$rateStr% प्रति दिन"),
            ).map { (p, label) ->
                Choice(label, baseWithBorrower.copy(entities = baseWithBorrower.entities.copy(ratePeriod = p)))
            }
            return Understanding.Clarify(
                AiStrings.tr(hi, "Is that $rateStr% per month, per year, per week or per day?", "क्या यह $rateStr% प्रति माह, प्रति वर्ष, प्रति सप्ताह या प्रति दिन है?"),
                choices,
            )
        }
        val ratePeriod = period ?: InterestRatePeriod.MONTHLY
        if (ratePeriod == InterestRatePeriod.CUSTOM && e.customPeriodDays == null) {
            return ask(baseWithBorrower, "custom_period_days", AiStrings.tr(hi, "Every how many days does the ${e.rate}% apply?", "यह ${e.rate}% हर कितने दिनों में लागू होता है?"))
        }
        val calc = e.interestType ?: InterestCalculationType.SIMPLE
        var compounding = CompoundingFrequency.NONE
        if (calc == InterestCalculationType.COMPOUND) {
            compounding = e.compounding ?: run {
                val choices = listOf(
                    CompoundingFrequency.MONTHLY to AiStrings.tr(hi, "Monthly", "मासिक"),
                    CompoundingFrequency.QUARTERLY to AiStrings.tr(hi, "Quarterly", "तिमाही"),
                    CompoundingFrequency.HALF_YEARLY to AiStrings.tr(hi, "Half-yearly", "छमाही"),
                    CompoundingFrequency.YEARLY to AiStrings.tr(hi, "Yearly", "वार्षिक"),
                ).map { (freq, label) ->
                    Choice(label, baseWithBorrower.copy(entities = baseWithBorrower.entities.copy(compounding = freq)))
                }
                return Understanding.Clarify(
                    AiStrings.tr(hi, "How often should the interest be added to the balance: monthly, quarterly or yearly?", "ब्याज कितनी बार जोड़ा जाए: मासिक, तिमाही या वार्षिक?"),
                    choices,
                )
            }
        }
        val lending = e.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: today
        if (lending.isAfter(today)) {
            return Understanding.Reject(AiStrings.tr(hi, "The lending date can't be in the future (${DateFormatter.format(lending)}).", "लोन देने की तारीख भविष्य की नहीं हो सकती (${DateFormatter.format(lending, true)})।"))
        }
        val maturity = e.maturityDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        if (maturity != null && !maturity.isAfter(lending)) {
            return Understanding.Reject(AiStrings.tr(hi, "The due date must be after the lending date (${DateFormatter.format(lending)}).", "अंतिम तिथि लोन देने की तारीख (${DateFormatter.format(lending, true)}) के बाद की होनी चाहिए।"))
        }

        val draftConfig = InterestConfiguration(
            id = "draft", calculationType = calc, rate = rate, ratePeriod = ratePeriod,
            customPeriodDays = if (ratePeriod == InterestRatePeriod.CUSTOM) e.customPeriodDays else null,
            dayCountConvention = InterestConfiguration.defaultDayCountFor(ratePeriod),
            compoundingFrequency = compounding, effectiveDate = lending, createdAt = Instant.EPOCH,
        )
        (InterestConfigurationValidator.validate(draftConfig) as? DomainResult.Failure)?.let { return Understanding.Reject(AiStrings.domainError(it.error, hi)) }

        val money = Money.ofPaise(principal)
        val requestedType = when {
            maturity != null -> LoanType.FIXED_TERM
            e.loanType != null -> e.loanType
            else -> parseLoanTypeFromText(userText)
        }
        val readyBase = baseWithBorrower.copy(
            entities = baseWithBorrower.entities.copy(
                ratePeriod = ratePeriod,
                interestType = calc,
                compounding = compounding.takeIf { calc == InterestCalculationType.COMPOUND },
                date = lending.toString(),
            ),
        )
        if (requestedType == null) {
            val threeM = lending.plusMonths(3)
            val sixM = lending.plusMonths(6)
            val oneY = lending.plusYears(1)
            val rateDesc = AiStrings.rateLabel(rate, ratePeriod, if (ratePeriod == InterestRatePeriod.CUSTOM) e.customPeriodDays else null, hi)
            val choices = listOf(
                Choice(
                    AiStrings.tr(hi, "Open-ended (no fixed due date)", "ओपन-एंडेड (कोई तय अंतिम तिथि नहीं)"),
                    readyBase.copy(entities = readyBase.entities.copy(loanType = LoanType.OPEN_ENDED, maturityDate = null)),
                ),
                Choice(
                    AiStrings.tr(hi, "Fixed-term — 3 months (${DateFormatter.format(threeM, false)})", "निश्चित अवधि — 3 महीने (${DateFormatter.format(threeM, true)})"),
                    readyBase.copy(entities = readyBase.entities.copy(loanType = LoanType.FIXED_TERM, maturityDate = threeM.toString())),
                ),
                Choice(
                    AiStrings.tr(hi, "Fixed-term — 6 months (${DateFormatter.format(sixM, false)})", "निश्चित अवधि — 6 महीने (${DateFormatter.format(sixM, true)})"),
                    readyBase.copy(entities = readyBase.entities.copy(loanType = LoanType.FIXED_TERM, maturityDate = sixM.toString())),
                ),
                Choice(
                    AiStrings.tr(hi, "Fixed-term — 1 year (${DateFormatter.format(oneY, false)})", "निश्चित अवधि — 1 साल (${DateFormatter.format(oneY, true)})"),
                    readyBase.copy(entities = readyBase.entities.copy(loanType = LoanType.FIXED_TERM, maturityDate = oneY.toString())),
                ),
                Choice(
                    AiStrings.tr(hi, "Fixed-term (another due date)", "निश्चित अवधि (कोई अन्य तिथि)"),
                    readyBase.copy(entities = readyBase.entities.copy(loanType = LoanType.FIXED_TERM, maturityDate = null)),
                ),
            )
            return Understanding.Clarify(
                AiStrings.tr(
                    hi,
                    "Is $who's ${money.formatInr()} loan ($rateDesc) open-ended or a fixed-term loan?",
                    "क्या $who का ${money.formatInr()} का लोन ($rateDesc) ओपन-एंडेड है या निश्चित अवधि (फिक्स्ड) वाला?",
                ),
                choices,
            )
        }
        if (requestedType == LoanType.FIXED_TERM && maturity == null) {
            val oneM = lending.plusMonths(1)
            val threeM = lending.plusMonths(3)
            val sixM = lending.plusMonths(6)
            val oneY = lending.plusYears(1)
            val fixedChoices = listOf(
                Choice(AiStrings.tr(hi, "In 1 month (${DateFormatter.format(oneM, false)})", "1 महीने बाद (${DateFormatter.format(oneM, true)})"), readyBase.copy(entities = readyBase.entities.copy(loanType = LoanType.FIXED_TERM, maturityDate = oneM.toString()))),
                Choice(AiStrings.tr(hi, "In 3 months (${DateFormatter.format(threeM, false)})", "3 महीने बाद (${DateFormatter.format(threeM, true)})"), readyBase.copy(entities = readyBase.entities.copy(loanType = LoanType.FIXED_TERM, maturityDate = threeM.toString()))),
                Choice(AiStrings.tr(hi, "In 6 months (${DateFormatter.format(sixM, false)})", "6 महीने बाद (${DateFormatter.format(sixM, true)})"), readyBase.copy(entities = readyBase.entities.copy(loanType = LoanType.FIXED_TERM, maturityDate = sixM.toString()))),
                Choice(AiStrings.tr(hi, "In 1 year (${DateFormatter.format(oneY, false)})", "1 साल बाद (${DateFormatter.format(oneY, true)})"), readyBase.copy(entities = readyBase.entities.copy(loanType = LoanType.FIXED_TERM, maturityDate = oneY.toString()))),
            )
            return Understanding.Clarify(
                AiStrings.tr(
                    hi,
                    "When is $who's fixed-term loan due for repayment? Pick a duration below or tell me a date (for example, \"1 June 2027\" or \"4 months\").",
                    "$who का फिक्स्ड लोन कब तक चुकाना है? नीचे से चुनें या तारीख बताएँ (जैसे \"1 June 2027\" या \"4 महीने\")।",
                ),
                fixedChoices,
            )
        }
        val loanType = if (maturity != null) LoanType.FIXED_TERM else LoanType.OPEN_ENDED
        val config = draftConfig

        val rows = mutableListOf(
            CardRow(AiStrings.tr(hi, "Borrower", "उधारकर्ता"), if (newName != null) "$borrowerName ${AiStrings.tr(hi, "(new)", "(नया)")}" else borrowerName, true),
            CardRow(AiStrings.tr(hi, "Amount lent", "दी गई राशि"), money.formatInr(), true),
            CardRow(AiStrings.tr(hi, "Interest", "ब्याज"), AiStrings.interestTermsSummary(rate, ratePeriod, config.customPeriodDays, calc, compounding, hi)),
            CardRow(
                AiStrings.tr(hi, "Loan type", "लोन का प्रकार"),
                if (loanType == LoanType.FIXED_TERM) AiStrings.tr(hi, "Fixed-term", "निश्चित अवधि (फिक्स्ड)") else AiStrings.tr(hi, "Open-ended", "ओपन-एंडेड"),
            ),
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
        val overdueCount = existingSummary?.loans?.count { it.status == LoanStatus.OVERDUE } ?: 0
        if (overdueCount > 0) {
            notes += AiStrings.tr(
                hi,
                "Note: $borrowerName already has $overdueCount overdue loan(s) in your ledger.",
                "ध्यान दें: $borrowerName के खाते में पहले से $overdueCount अवधि-पार लोन हैं।",
            )
        }
        if (loanType == LoanType.FIXED_TERM && maturity != null && !maturity.isAfter(today)) {
            notes += AiStrings.tr(
                hi,
                "Since ${DateFormatter.format(maturity)} is already past or today, this loan will start marked as overdue if unpaid.",
                "चूंकि ${DateFormatter.format(maturity, true)} बीत चुकी है या आज है, यह लोन बिना भुगतान के तुरंत अवधि-पार माना जाएगा।",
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

    private suspend fun editLoan(i: Interpretation, userText: String = "", hi: Boolean = false): Understanding {
        val e = i.entities
        if ("principal" in e.invalidFields || "amount" in e.invalidFields) {
            return Understanding.Reject(AiStrings.tr(hi, "That loan amount isn't valid.", "लोन की यह राशि मान्य नहीं है।"))
        }
        if ("interest_rate" in e.invalidFields) {
            return Understanding.Reject(AiStrings.tr(hi, "That interest rate isn't valid.", "यह ब्याज दर मान्य नहीं है।"))
        }
        return withBorrower(i, mutating = true, hi = hi, userText = userText) { bs ->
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
                    extractLoanDueDateFromText(userText, loan.lendingDate)
                }
                val requestedOpenEnded = e.loanType == LoanType.OPEN_ENDED || parseLoanTypeFromText(userText) == LoanType.OPEN_ENDED
                val clearMaturityDate = requestedOpenEnded && loan.maturityDate != null && requestedMaturity == null
                val maturityChanged = clearMaturityDate || (requestedMaturity != null && requestedMaturity != loan.maturityDate)
                val targetMaturity = if (clearMaturityDate) null else requestedMaturity ?: loan.maturityDate
                val targetLoanType = if (clearMaturityDate) LoanType.OPEN_ENDED else if (targetMaturity != null) LoanType.FIXED_TERM else loan.loanType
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
                    newMaturityDate = targetMaturity?.toString()?.takeIf { maturityChanged && !clearMaturityDate },
                    currentRate = curRateStr,
                    currentRatePeriod = curCfg.ratePeriod,
                    currentCustomPeriodDays = curCfg.customPeriodDays,
                    newRate = newRateStr.takeIf { wantRateChange },
                    newRatePeriod = targetPeriod.takeIf { wantRateChange },
                    newCustomPeriodDays = targetCustomDays.takeIf { wantRateChange },
                    rateEffectiveDate = effectiveDate?.toString(),
                    card = ConfirmationCard(AiStrings.tr(hi, "Edit this loan?", "यह लोन बदलें?"), rows, notes),
                    clearMaturityDate = clearMaturityDate,
                )
                Understanding.Propose(action)
            }
        }
    }

    // ------------------------------------------------------------------ repayment

    private suspend fun recordRepayment(
        i: Interpretation,
        userText: String = "",
        recentTurns: List<String> = emptyList(),
        hi: Boolean = false,
    ): Understanding {
        val borrowerResolved = resolveContextualBorrower(i, userText, recentTurns)
        val rawAmount = resolveContextualAmountPaise(borrowerResolved, userText, recentTurns, forWhatIf = false)
        val basis = borrowerResolved.entities.interestBasis ?: parsePrincipalBasisFromText(userText)
        val base = borrowerResolved.copy(
            intent = IntentType.RECORD_REPAYMENT,
            entities = borrowerResolved.entities.copy(amountPaise = rawAmount, principalPaise = null, interestBasis = basis),
        )
        return withBorrower(base, mutating = true, hi = hi, userText = userText) { bs ->
            val amount = base.entities.amountPaise
            if ("amount" in i.entities.invalidFields || amount == null) {
                return@withBorrower ask(base, "amount", AiStrings.tr(hi, "How much did ${bs.borrower.name} pay?", "${bs.borrower.name} ने कितना भुगतान किया?"))
            }
            if (amount <= 0) {
                return@withBorrower Understanding.Reject(AiStrings.tr(hi, "A repayment must be more than zero.", "भुगतान की राशि शून्य से अधिक होनी चाहिए।"))
            }
            chooseLoan(base, bs, open = true, hi = hi) { loan ->
                val today = ledger.today
                val hasResolvedChoiceDate = i.intent == IntentType.RECORD_REPAYMENT && i.resolvedLoanId != null && i.entities.date != null
                val vagueMonth = !hasResolvedChoiceDate && hasVagueMonthWithoutDay(userText)
                val date = when {
                    hasResolvedChoiceDate -> runCatching { LocalDate.parse(i.entities.date) }.getOrNull() ?: today
                    vagueMonth -> null
                    else -> resolveExplicitPastOrTodayDateFromText(userText, recentTurns.firstOrNull().orEmpty())
                        ?: inheritDateFromRepaymentPrompt(userText, recentTurns)
                        ?: i.entities.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                        ?: today
                }
                if (date == null) {
                    val amtText = Money.ofPaise(amount).formatInr()
                    val candidateDates = buildVagueMonthDateChoices(userText, loan.loan.lendingDate, today)
                    val choices = candidateDates.map { d ->
                        Choice(
                            when (d) {
                                today -> AiStrings.tr(hi, "Today (${DateFormatter.format(d, false)})", "आज (${DateFormatter.format(d, true)})")
                                today.minusDays(1) -> AiStrings.tr(hi, "Yesterday (${DateFormatter.format(d, false)})", "कल (${DateFormatter.format(d, true)})")
                                else -> DateFormatter.format(d, hi)
                            },
                            base.copy(
                                resolvedBorrowerId = bs.borrower.id,
                                resolvedLoanId = loan.loan.id,
                                entities = base.entities.copy(date = d.toString()),
                            ),
                        )
                    }
                    return@chooseLoan Understanding.Clarify(
                        AiStrings.tr(
                            hi,
                            "On which date did ${bs.borrower.name} pay $amtText? Pick a date below or type it (for example, 10 Dec 2026).",
                            "${bs.borrower.name} ने $amtText किस तारीख को दिए? नीचे से चुनें या तारीख बताएँ (जैसे 10 Dec 2026)।",
                        ),
                        choices,
                    )
                }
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
                        val hasInterestRate = (loan.balance?.effectiveRate?.ratePercent ?: BigDecimal.ZERO).signum() > 0
                        val asksInterestBasis = !v.settlesLoan &&
                            v.toPrincipal.isPositive &&
                            v.remainingPrincipal < loan.loan.principal &&
                            hasInterestRate &&
                            basis == null
                        if (asksInterestBasis) {
                            val withDate = base.copy(
                                resolvedBorrowerId = bs.borrower.id,
                                resolvedLoanId = loan.loan.id,
                                entities = base.entities.copy(amountPaise = amount, date = date.toString()),
                            )
                            val origAmt = loan.loan.principal.formatInr()
                            val remAmt = v.remainingPrincipal.formatInr()
                            val choices = listOf(
                                Choice(
                                    AiStrings.tr(hi, "Remaining balance ($remAmt)", "बकाया मूलधन पर ($remAmt)"),
                                    withDate.copy(entities = withDate.entities.copy(interestBasis = InterestPrincipalBasis.REMAINING_PRINCIPAL)),
                                ),
                                Choice(
                                    AiStrings.tr(hi, "Full original amount ($origAmt)", "पूरी मूल राशि पर ($origAmt)"),
                                    withDate.copy(entities = withDate.entities.copy(interestBasis = InterestPrincipalBasis.FULL_PRINCIPAL)),
                                ),
                            )
                            return@chooseLoan Understanding.Clarify(
                                AiStrings.tr(
                                    hi,
                                    "This partial payment on ${DateFormatter.format(date)} reduces ${bs.borrower.name}'s principal from $origAmt to $remAmt. After this payment, should interest be calculated on the remaining balance or the full original amount?",
                                    "${DateFormatter.format(date, true)} को इस आंशिक भुगतान के बाद ${bs.borrower.name} का मूलधन $origAmt से घटकर $remAmt हो जाएगा। इसके बाद ब्याज बकाया मूलधन पर लगना चाहिए या पूरी मूल राशि पर?",
                                ),
                                choices,
                            )
                        }

                        val rows = mutableListOf(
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
                        val notes = mutableListOf<String>()
                        if (v.settlesLoan) {
                            notes += AiStrings.tr(hi, "This pays the loan off in full.", "इससे यह लोन पूरी तरह चुकता हो जाएगा।")
                        } else if (basis == InterestPrincipalBasis.FULL_PRINCIPAL) {
                            notes += AiStrings.tr(
                                hi,
                                "Ongoing interest will continue on the full original amount (${loan.loan.principal.formatInr()}).",
                                "आगे का ब्याज पूरी मूल राशि (${loan.loan.principal.formatInr()}) पर लागू रहेगा।",
                            )
                        } else if (basis == InterestPrincipalBasis.REMAINING_PRINCIPAL && v.toPrincipal.isPositive) {
                            notes += AiStrings.tr(
                                hi,
                                "Ongoing interest will apply only to the remaining principal (${v.remainingPrincipal.formatInr()}).",
                                "आगे का ब्याज केवल बकाया मूलधन (${v.remainingPrincipal.formatInr()}) पर लगेगा।",
                            )
                        }
                        Understanding.Propose(
                            RecordRepaymentAction(
                                id = id,
                                loanId = loan.loan.id,
                                borrowerName = bs.borrower.name,
                                amountPaise = amount,
                                date = date.toString(),
                                card = ConfirmationCard(AiStrings.tr(hi, "Record this repayment?", "यह भुगतान दर्ज करें?"), rows, notes),
                                principalBasis = basis,
                            ),
                        )
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ what-if repayment simulation

    private suspend fun simulateRepayment(
        i: Interpretation,
        userText: String,
        recentTurns: List<String>,
        hi: Boolean,
    ): Understanding {
        val borrowerResolved = resolveContextualBorrower(i, userText, recentTurns)
        val rawAmount = resolveContextualAmountPaise(borrowerResolved, userText, recentTurns, forWhatIf = true)
        val resolvedDate = resolveWhatIfReturnDate(borrowerResolved, userText, recentTurns)
        val basis = borrowerResolved.entities.interestBasis ?: parsePrincipalBasisFromText(userText)
        val base = borrowerResolved.copy(
            intent = IntentType.SIMULATE_REPAYMENT,
            entities = borrowerResolved.entities.copy(
                amountPaise = rawAmount,
                principalPaise = null,
                date = resolvedDate?.toString(),
                interestBasis = basis,
            ),
        )
        if (base.entities.borrowerName == null && base.resolvedBorrowerId == null) {
            return ask(
                base,
                "borrower_name",
                AiStrings.tr(
                    hi,
                    "Who would make this hypothetical repayment?",
                    "यह अनुमानित भुगतान किस उधारकर्ता के लिए देखना है?",
                ),
            )
        }
        return withBorrower(base, mutating = false, hi = hi, userText = userText) { bs ->
            chooseLoan(
                base,
                bs,
                open = true,
                emptyOpenMessage = AiStrings.tr(hi, "${bs.borrower.name} has no open loans to simulate a repayment on.", "${bs.borrower.name} का अनुमान देखने के लिए कोई सक्रिय लोन नहीं है।"),
                hi = hi,
            ) { loan ->
                if ("amount" in i.entities.invalidFields || (rawAmount != null && rawAmount <= 0)) {
                    return@chooseLoan Understanding.Reject(AiStrings.tr(hi, "The payment amount must be more than zero.", "भुगतान की राशि शून्य से अधिक होनी चाहिए।"))
                }
                val today = ledger.today
                if (rawAmount == null) {
                    val curBal = loan.balance
                    val choices = mutableListOf<Choice>()
                    val withLoan = base.copy(resolvedBorrowerId = bs.borrower.id, resolvedLoanId = loan.loan.id)
                    if (curBal != null) {
                        val interestAmt = curBal.totalInterest
                        val halfPrincipal = Money.ofPaise((curBal.outstandingPrincipal.paise / 2 / 100) * 100)
                        if (interestAmt.isPositive && interestAmt < curBal.totalOutstanding) {
                            choices += Choice(
                                AiStrings.tr(hi, "Interest only (${interestAmt.formatInr()}) today", "केवल ब्याज (${interestAmt.formatInr()}) आज"),
                                withLoan.copy(entities = withLoan.entities.copy(amountPaise = interestAmt.paise, date = today.toString())),
                            )
                        }
                        if (halfPrincipal.isPositive && halfPrincipal < curBal.totalOutstanding) {
                            choices += Choice(
                                AiStrings.tr(hi, "Half of principal (${halfPrincipal.formatInr()})", "आधा मूलधन (${halfPrincipal.formatInr()})"),
                                withLoan.copy(entities = withLoan.entities.copy(amountPaise = halfPrincipal.paise, date = null)),
                            )
                        }
                        if (curBal.totalOutstanding.isPositive) {
                            choices += Choice(
                                AiStrings.tr(hi, "Full balance today (${curBal.totalOutstanding.formatInr()})", "आज पूरा बकाया (${curBal.totalOutstanding.formatInr()})"),
                                withLoan.copy(entities = withLoan.entities.copy(amountPaise = curBal.totalOutstanding.paise, date = today.toString())),
                            )
                        }
                    }
                    return@chooseLoan Understanding.Clarify(
                        AiStrings.tr(
                            hi,
                            "How much would ${bs.borrower.name} pay back? Type any amount (for example, ₹2,000) or pick one below — I'll ask when it's returned next.",
                            "${bs.borrower.name} कितना भुगतान करेंगे? कोई भी राशि लिखें (जैसे ₹2,000) या नीचे से चुनें — फिर कब लौटाएँगे यह पूछूँगा।",
                        ),
                        choices,
                    )
                }

                if (resolvedDate == null) {
                    val withAmount = base.copy(resolvedBorrowerId = bs.borrower.id, resolvedLoanId = loan.loan.id)
                    val amtText = Money.ofPaise(rawAmount).formatInr()
                    val oneMonth = today.plusMonths(1)
                    val endNextMonth = YearMonth.from(today).plusMonths(1).atEndOfMonth()
                    val choices = mutableListOf(
                        Choice(
                            AiStrings.tr(hi, "Today (${DateFormatter.format(today, false)})", "आज (${DateFormatter.format(today, true)})"),
                            withAmount.copy(entities = withAmount.entities.copy(date = today.toString())),
                        ),
                        Choice(
                            AiStrings.tr(hi, "In 1 month (${DateFormatter.format(oneMonth, false)})", "1 महीने बाद (${DateFormatter.format(oneMonth, true)})"),
                            withAmount.copy(entities = withAmount.entities.copy(date = oneMonth.toString())),
                        ),
                        Choice(
                            AiStrings.tr(hi, "End of next month (${DateFormatter.format(endNextMonth, false)})", "अगले महीने के अंत (${DateFormatter.format(endNextMonth, true)})"),
                            withAmount.copy(entities = withAmount.entities.copy(date = endNextMonth.toString())),
                        ),
                    )
                    loan.loan.maturityDate?.takeIf { it.isAfter(today) && it != oneMonth && it != endNextMonth }?.let { due ->
                        choices += Choice(
                            AiStrings.tr(hi, "On due date (${DateFormatter.format(due, false)})", "अंतिम तिथि (${DateFormatter.format(due, true)})"),
                            withAmount.copy(entities = withAmount.entities.copy(date = due.toString())),
                        )
                    }
                    return@chooseLoan Understanding.Clarify(
                        AiStrings.tr(
                            hi,
                            "If ${bs.borrower.name} returns $amtText, when would the payment be made? Pick a date below or tell me (for example, \"15 Feb 2027\" or \"after 2 months\").",
                            "यदि ${bs.borrower.name} $amtText लौटाते हैं, तो यह भुगतान कब होगा? नीचे से चुनें या तारीख बताएँ (जैसे \"15 Feb 2027\" या \"2 महीने बाद\")।",
                        ),
                        choices,
                    )
                }

                if (resolvedDate.isBefore(loan.loan.lendingDate)) {
                    return@chooseLoan Understanding.Reject(
                        AiStrings.tr(
                            hi,
                            "That loan started on ${DateFormatter.format(loan.loan.lendingDate)}, so the simulated return date can't be before then.",
                            "यह लोन ${DateFormatter.format(loan.loan.lendingDate, true)} को शुरू हुआ था, इसलिए उससे पहले की तारीख पर भुगतान का अनुमान नहीं निकल सकता।",
                        ),
                    )
                }

                if (basis == null) {
                    val simCheck = ledger.simulateRepayment(
                        NewRepayment(loan.loan.id, Money.ofPaise(rawAmount), resolvedDate, PaymentMethod.CASH),
                        InterestPrincipalBasis.REMAINING_PRINCIPAL,
                    )
                    val simPreview = (simCheck as? DomainResult.Success)?.value?.preview
                    val hasRate = (loan.balance?.effectiveRate?.ratePercent ?: BigDecimal.ZERO).signum() > 0
                    if (simPreview != null &&
                        !simPreview.settlesLoan &&
                        simPreview.toPrincipal.isPositive &&
                        simPreview.remainingPrincipal < loan.loan.principal &&
                        hasRate
                    ) {
                        val origAmt = loan.loan.principal.formatInr()
                        val remAmt = simPreview.remainingPrincipal.formatInr()
                        val withDate = base.copy(resolvedBorrowerId = bs.borrower.id, resolvedLoanId = loan.loan.id)
                        val choices = listOf(
                            Choice(
                                AiStrings.tr(hi, "Remaining balance ($remAmt)", "बकाया मूलधन पर ($remAmt)"),
                                withDate.copy(entities = withDate.entities.copy(interestBasis = InterestPrincipalBasis.REMAINING_PRINCIPAL)),
                            ),
                            Choice(
                                AiStrings.tr(hi, "Full original amount ($origAmt)", "पूरी मूल राशि पर ($origAmt)"),
                                withDate.copy(entities = withDate.entities.copy(interestBasis = InterestPrincipalBasis.FULL_PRINCIPAL)),
                            ),
                        )
                        return@chooseLoan Understanding.Clarify(
                            AiStrings.tr(
                                hi,
                                "If ${bs.borrower.name} returns ${Money.ofPaise(rawAmount).formatInr()} on ${DateFormatter.format(resolvedDate)}, principal drops from $origAmt to $remAmt. After that, should future interest be on the remaining balance or the full original amount?",
                                "यदि ${bs.borrower.name} ${DateFormatter.format(resolvedDate, true)} को ${Money.ofPaise(rawAmount).formatInr()} लौटाते हैं, तो मूलधन $origAmt से घटकर $remAmt रह जाएगा। इसके बाद ब्याज बकाया मूलधन पर लगना चाहिए या पूरी मूल राशि पर?",
                            ),
                            choices,
                        )
                    }
                }

                Understanding.Query(
                    LedgerQuery.SimulateRepayment(
                        loan.loan.id,
                        rawAmount,
                        resolvedDate,
                        basis ?: InterestPrincipalBasis.REMAINING_PRINCIPAL,
                    ),
                )
            }
        }
    }

    private suspend fun resolveContextualBorrower(i: Interpretation, userText: String, recentTurns: List<String>): Interpretation {
        val explicitCurrent = recoverExplicitBorrower(i.copy(entities = i.entities.copy(borrowerName = null), resolvedBorrowerId = null), userText)
        if (explicitCurrent.resolvedBorrowerId != null || explicitCurrent.entities.borrowerName != null) {
            return explicitCurrent.copy(entities = i.entities.copy(borrowerName = explicitCurrent.entities.borrowerName ?: i.entities.borrowerName))
        }
        val cleared = overrideStaleUnmatchedBorrower(i, userText)
        if (cleared.resolvedBorrowerId != null) return cleared
        val eName = cleared.entities.borrowerName?.trim().takeIf { !it.isNullOrEmpty() }
        if (eName != null && (userText.isBlank() || NameMatcher.mentionsBorrower(userText, eName))) return cleared
        for (turn in recentTurns) {
            if (turn.isBlank()) continue
            val recovered = recoverExplicitBorrower(Interpretation(i.intent), turn)
            if (recovered.resolvedBorrowerId != null || recovered.entities.borrowerName != null) {
                return cleared.copy(
                    entities = cleared.entities.copy(borrowerName = recovered.entities.borrowerName ?: eName),
                    resolvedBorrowerId = recovered.resolvedBorrowerId,
                )
            }
        }
        return cleared
    }

    private fun resolveContextualAmountPaise(
        i: Interpretation,
        userText: String,
        recentTurns: List<String>,
        forWhatIf: Boolean,
    ): Long? {
        if (userText.isBlank()) return i.entities.amountPaise ?: i.entities.principalPaise
        extractExplicitRupeesPaise(userText)?.let { return it }
        val modelAmt = i.entities.amountPaise ?: i.entities.principalPaise
        if (modelAmt != null && modelAmt > 0 && hasNumericCueForAmount(userText)) {
            return modelAmt
        }
        // Only carry an amount forward from consecutive active clarification turns (never from unrelated loan summaries).
        for (turn in recentTurns) {
            val isSameThreadTurn = if (forWhatIf) {
                looksLikeWhatIfAssistantMessage(turn) || looksLikeHypotheticalRepayment(turn)
            } else {
                looksLikeRepaymentClarificationMessage(turn) || looksLikeExplicitRepaymentStatement(turn)
            }
            if (!isSameThreadTurn) break
            extractExplicitRupeesPaise(turn)?.let { return it }
        }
        return null
    }

    private fun resolveExplicitPastOrTodayDateFromText(userText: String, priorText: String): LocalDate? {
        if (userText.isBlank()) return null
        if (TODAY_CUE.containsMatchIn(userText) || TODAY_HINDI.any { userText.contains(it) }) return ledger.today
        if (YESTERDAY_CUE.containsMatchIn(userText) || YESTERDAY_HINDI.any { userText.contains(it) }) return ledger.today.minusDays(1)
        return resolveTextDate(userText, priorText)
    }

    private fun inheritDateFromRepaymentPrompt(userText: String, recentTurns: List<String>): LocalDate? {
        val basisPicked = parsePrincipalBasisFromText(userText) != null ||
            userText.trim().split(Regex("\\s+")).size <= 4
        if (!basisPicked) return null
        for (turn in recentTurns) {
            if (!looksLikeRepaymentClarificationMessage(turn)) break
            extractExactDateFromPrompt(turn)?.let { return it }
        }
        return null
    }

    private fun extractExactDateFromPrompt(text: String): LocalDate? =
        MONTH_YEAR_IN_TEXT.find(text)?.let { m ->
            val day = m.groupValues[1].toIntOrNull() ?: return@let null
            val month = parseMonthName(m.groupValues[2]) ?: return@let null
            val year = m.groupValues[3].toIntOrNull() ?: return@let null
            runCatching { LocalDate.of(year, month, day) }.getOrNull()
        }

    private fun buildVagueMonthDateChoices(userText: String, lendingDate: LocalDate, today: LocalDate): List<LocalDate> {
        val lower = userText.lowercase()
        val isLastMonth = lower.contains("last month") || lower.contains("pichle mahine") || lower.contains("पिछले महीने")
        val targetMonth = if (isLastMonth) YearMonth.from(today).minusMonths(1) else YearMonth.from(today)
        val candidates = if (isLastMonth) {
            listOf(targetMonth.atEndOfMonth(), targetMonth.atDay(minOf(15, targetMonth.lengthOfMonth())), targetMonth.atDay(1))
        } else {
            val midDay = targetMonth.atDay(minOf(15, today.dayOfMonth))
            listOf(today, today.minusDays(1), midDay, targetMonth.atDay(1))
        }
        return candidates.distinct().filter { !it.isBefore(lendingDate) && !it.isAfter(today) }.ifEmpty { listOf(today) }
    }

    private fun resolveWhatIfReturnDate(i: Interpretation, userText: String, recentTurns: List<String>): LocalDate? {
        if (i.intent == IntentType.SIMULATE_REPAYMENT && i.resolvedLoanId != null && i.entities.date != null) {
            runCatching { LocalDate.parse(i.entities.date) }.getOrNull()?.let { return it }
        }
        val priorText = recentTurns.firstOrNull().orEmpty()
        resolveExplicitReturnDateFromText(userText, priorText)?.let { return it }
        val modelDate = i.entities.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?: i.entities.month?.let { runCatching { YearMonth.parse(it).atEndOfMonth() }.getOrNull() }
        // Ignore blindly copied "$today" defaults from small local prompts unless the user actually spoke a date/today word.
        if (modelDate != null && modelDate != ledger.today && userTextContainsDateHint(userText)) {
            return modelDate
        }
        if (parsePrincipalBasisFromText(userText) != null) {
            for (turn in recentTurns) {
                if (!looksLikeWhatIfAssistantMessage(turn) && !looksLikeHypotheticalRepayment(turn)) break
                extractExactDateFromPrompt(turn)?.let { return it }
            }
        }
        return null
    }

    private fun resolveExplicitReturnDateFromText(userText: String, priorText: String): LocalDate? {
        if (userText.isBlank()) return null
        if (TODAY_CUE.containsMatchIn(userText) || TODAY_HINDI.any { userText.contains(it) }) return ledger.today
        if (DAY_AFTER_TOMORROW_CUE.containsMatchIn(userText) || DAY_AFTER_TOMORROW_HINDI.any { userText.contains(it) }) return ledger.today.plusDays(2)
        if (TOMORROW_CUE.containsMatchIn(userText) || TOMORROW_HINDI.any { userText.contains(it) }) return ledger.today.plusDays(1)
        if (END_OF_NEXT_MONTH_CUE.containsMatchIn(userText) || END_OF_NEXT_MONTH_HINDI.any { userText.contains(it) }) {
            return YearMonth.from(ledger.today).plusMonths(1).atEndOfMonth()
        }
        if (END_OF_THIS_MONTH_CUE.containsMatchIn(userText) || END_OF_THIS_MONTH_HINDI.any { userText.contains(it) }) {
            return YearMonth.from(ledger.today).atEndOfMonth()
        }
        if (NEXT_MONTH_CUE.containsMatchIn(userText) || NEXT_MONTH_HINDI.any { userText.contains(it) }) {
            return ledger.today.plusMonths(1)
        }
        resolveTextDate(userText, priorText)?.let { return it }
        HINDI_RELATIVE_DURATION_IN_TEXT.find(userText)?.let { m ->
            val count = m.groupValues[1].toLongOrNull() ?: return null
            return when (m.groupValues[2]) {
                "दिन" -> ledger.today.plusDays(count)
                "सप्ताह", "हफ्ते", "हफ्ता" -> ledger.today.plusWeeks(count)
                "महीने", "महीना", "माह" -> ledger.today.plusMonths(count)
                "साल", "वर्ष" -> ledger.today.plusYears(count)
                else -> null
            }
        }
        return null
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

    private suspend fun needsBorrower(
        i: Interpretation,
        hi: Boolean,
        userText: String = "",
        then: suspend (BorrowerSummary) -> Understanding,
    ): Understanding =
        if (i.entities.borrowerName == null && i.resolvedBorrowerId == null) {
            ask(i, "borrower_name", AiStrings.tr(hi, "Which borrower do you mean?", "आप किस उधारकर्ता की बात कर रहे हैं?"))
        } else {
            withBorrower(i, mutating = false, hi = hi, userText = userText, then = then)
        }

    private suspend fun withBorrower(
        i: Interpretation,
        mutating: Boolean,
        hi: Boolean,
        userText: String = "",
        then: suspend (BorrowerSummary) -> Understanding,
    ): Understanding =
        when (val r = resolveBorrower(i, mutating, allowNew = false, hi = hi, userText = userText)) {
            is Resolution.Existing -> then(r.summary)
            is Resolution.Stop -> r.understanding
            is Resolution.New -> error("unreachable")
        }

    /**
     * Never guesses between people. One exact or one partial match is used (the confirmation card always shows the full name);
     * several matches become a question; only a near-miss spelling becomes a "did you mean" question.
     */
    private suspend fun resolveBorrower(
        i: Interpretation,
        mutating: Boolean,
        allowNew: Boolean,
        hi: Boolean,
        userText: String = "",
    ): Resolution {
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
            NameMatcher.Quality.FUZZY -> {
                val prompt = if (match.ids.size == 1) {
                    val candidateName = byId.getValue(match.ids[0]).borrower.name
                    AiStrings.tr(
                        hi,
                        "No user named \"$name\" found. Did you mean $candidateName?",
                        "\"$name\" नाम का कोई व्यक्ति नहीं मिला। क्या आपका मतलब $candidateName से था?",
                    )
                } else {
                    AiStrings.tr(
                        hi,
                        "No user named \"$name\" found. Did you mean one of these?",
                        "\"$name\" नाम का कोई व्यक्ति नहीं मिला। क्या आपका मतलब इनमें से किसी से था?",
                    )
                }
                Resolution.Stop(Understanding.Clarify(
                    prompt,
                    match.ids.take(4).map { id -> Choice(describe(byId.getValue(id)), i.copy(resolvedBorrowerId = id)) } +
                        if (allowNew) listOf(Choice(AiStrings.tr(hi, "No, add \"$name\" as a new borrower", "नहीं, \"$name\" को नए उधारकर्ता के रूप में जोड़ें"), i.copy(resolvedBorrowerId = NEW_BORROWER))) else emptyList(),
                ))
            }
            NameMatcher.Quality.NONE -> when {
                allowNew -> Resolution.New(name)
                userText.isNotBlank() -> {
                    val parsedRate = extractRateFromText(userText)
                    val parsedDue = extractLoanDueDateFromText(userText, ledger.today)
                    val parsedLoanType = if (parsedDue != null) LoanType.FIXED_TERM else i.entities.loanType ?: parseLoanTypeFromText(userText)
                    val createLoanChoice = Choice(
                        AiStrings.tr(hi, "Create a new loan for \"$name\"", "\"$name\" के लिए नया लोन बनाएँ"),
                        Interpretation(
                            IntentType.CREATE_LOAN,
                            Entities(
                                borrowerName = name,
                                principalPaise = i.entities.principalPaise ?: i.entities.amountPaise ?: extractExplicitRupeesPaise(userText),
                                rate = i.entities.rate ?: parsedRate?.first,
                                ratePeriod = i.entities.ratePeriod ?: parsedRate?.second,
                                interestType = i.entities.interestType ?: parseInterestTypeFromText(userText),
                                compounding = i.entities.compounding ?: parseCompoundingFromText(userText),
                                loanType = parsedLoanType,
                                maturityDate = i.entities.maturityDate ?: parsedDue?.toString(),
                            ),
                            resolvedBorrowerId = NEW_BORROWER,
                        ),
                    )
                    val addBorrowerChoice = Choice(
                        AiStrings.tr(hi, "Add \"$name\" as a new borrower", "\"$name\" को नए उधारकर्ता के रूप में जोड़ें"),
                        Interpretation(IntentType.ADD_BORROWER, Entities(borrowerName = name, phoneNumber = i.entities.phoneNumber)),
                    )
                    Resolution.Stop(
                        Understanding.Clarify(
                            AiStrings.tr(
                                hi,
                                "I couldn't find a borrower named \"$name\" in your ledger. Would you like to add \"$name\" as a new borrower or create a new loan?",
                                "आपके खाते में \"$name\" नाम का कोई उधारकर्ता नहीं मिला। क्या आप \"$name\" को नया उधारकर्ता जोड़ना या नया लोन बनाना चाहते हैं?",
                            ),
                            listOf(createLoanChoice, addBorrowerChoice),
                        ),
                    )
                }
                else -> Resolution.Stop(Understanding.Reject(AiStrings.tr(hi, "I couldn't find a borrower named \"$name\" in your ledger.", "आपके खाते में \"$name\" नाम का कोई उधारकर्ता नहीं मिला।")))
            }
        }
    }

    /** Prefers the model's own (language-matched) question when it asked about the same missing field; otherwise a local one. */
    private fun ask(i: Interpretation, field: String, fallback: String): Understanding {
        val modelQuestion = i.clarificationQuestion
        val modelAskedThis = i.missingFields.any { it.equals(field, ignoreCase = true) } || (field == "interest_period" && i.missingFields.any { it.contains("period", true) })
        return Understanding.Clarify(if (modelQuestion != null && modelAskedThis && i.missingFields.size <= 1) modelQuestion else fallback)
    }

    // ------------------------------------------------------------------ pending proposal & anti-echo smart conditions

    private suspend fun handlePendingProposalTurn(
        i: Interpretation,
        userText: String,
        recentTurns: List<String>,
        pending: ProposedAction,
        hi: Boolean,
    ): Understanding? {
        val trimmed = userText.trim()
        if (trimmed.isEmpty()) return null
        if (hasDifferentExistingBorrower(userText, pending)) return null

        when (pending) {
            is CreateLoanAction -> {
                val basePending = pending.toInterpretation().copy(resolvedLoanId = UPDATE_PENDING)
                val lending = runCatching { LocalDate.parse(pending.lendingDate) }.getOrNull() ?: ledger.today
                val asksOpenOrFixed = isAskingOpenEndedOrFixed(userText) && !looksLikeExplicitChangeToLoanType(userText)
                if (asksOpenOrFixed) {
                    val rateLabel = AiStrings.rateLabel(BigDecimal(pending.rate), pending.ratePeriod, pending.customPeriodDays, hi)
                    val calcDesc = if (pending.calculationType == InterestCalculationType.COMPOUND) {
                        AiStrings.tr(hi, "compound", "चक्रवृद्धि")
                    } else {
                        AiStrings.tr(hi, "simple", "साधारण")
                    }
                    val threeM = lending.plusMonths(3)
                    val sixM = lending.plusMonths(6)
                    val oneY = lending.plusYears(1)
                    if (pending.loanType == LoanType.OPEN_ENDED) {
                        val choices = listOf(
                            Choice(
                                AiStrings.tr(hi, "Keep Open-ended (no fixed due date)", "ओपन-एंडेड ही रखें (कोई तय तिथि नहीं)"),
                                basePending.copy(entities = basePending.entities.copy(loanType = LoanType.OPEN_ENDED, maturityDate = null)),
                            ),
                            Choice(
                                AiStrings.tr(hi, "Make Fixed-term — 3 months (${DateFormatter.format(threeM, false)})", "निश्चित अवधि — 3 महीने (${DateFormatter.format(threeM, true)})"),
                                basePending.copy(entities = basePending.entities.copy(loanType = LoanType.FIXED_TERM, maturityDate = threeM.toString())),
                            ),
                            Choice(
                                AiStrings.tr(hi, "Make Fixed-term — 6 months (${DateFormatter.format(sixM, false)})", "निश्चित अवधि — 6 महीने (${DateFormatter.format(sixM, true)})"),
                                basePending.copy(entities = basePending.entities.copy(loanType = LoanType.FIXED_TERM, maturityDate = sixM.toString())),
                            ),
                            Choice(
                                AiStrings.tr(hi, "Make Fixed-term — 1 year (${DateFormatter.format(oneY, false)})", "निश्चित अवधि — 1 साल (${DateFormatter.format(oneY, true)})"),
                                basePending.copy(entities = basePending.entities.copy(loanType = LoanType.FIXED_TERM, maturityDate = oneY.toString())),
                            ),
                            Choice(
                                AiStrings.tr(hi, "Make Fixed-term (another due date)", "निश्चित अवधि (कोई अन्य तिथि)"),
                                basePending.copy(entities = basePending.entities.copy(loanType = LoanType.FIXED_TERM, maturityDate = null)),
                            ),
                        )
                        return Understanding.Clarify(
                            AiStrings.tr(
                                hi,
                                "This pending loan for ${pending.borrowerName} (${Money.ofPaise(pending.principalPaise).formatInr()} at $rateLabel, $calcDesc) is currently Open-ended (no fixed due date). Would you like to keep it open-ended or switch it to a fixed-term loan?",
                                "${pending.borrowerName} के लिए यह प्रतीक्षारत लोन (${Money.ofPaise(pending.principalPaise).formatInr()}, $rateLabel, $calcDesc) अभी ओपन-एंडेड है (कोई तय अंतिम तिथि नहीं)। क्या आप इसे ओपन-एंडेड ही रखना चाहते हैं या निश्चित अवधि (फिक्स्ड) वाला बनाना चाहते हैं?",
                            ),
                            choices,
                        )
                    } else {
                        val due = pending.maturityDate?.let { DateFormatter.format(LocalDate.parse(it), hi) }.orEmpty()
                        val choices = listOf(
                            Choice(
                                AiStrings.tr(hi, "Keep Fixed-term (due $due)", "निश्चित अवधि ही रखें (अंतिम तिथि $due)"),
                                basePending.copy(entities = basePending.entities.copy(loanType = LoanType.FIXED_TERM)),
                            ),
                            Choice(
                                AiStrings.tr(hi, "Switch to Open-ended (no fixed date)", "ओपन-एंडेड करें (कोई तय तिथि नहीं)"),
                                basePending.copy(entities = basePending.entities.copy(loanType = LoanType.OPEN_ENDED, maturityDate = null)),
                            ),
                            Choice(
                                AiStrings.tr(hi, "Change due date", "अंतिम तिथि बदलें"),
                                basePending.copy(entities = basePending.entities.copy(loanType = LoanType.FIXED_TERM, maturityDate = null)),
                            ),
                        )
                        return Understanding.Clarify(
                            AiStrings.tr(
                                hi,
                                "This pending loan for ${pending.borrowerName} (${Money.ofPaise(pending.principalPaise).formatInr()} at $rateLabel, $calcDesc) is Fixed-term (due on $due). Keep it fixed-term or switch it?",
                                "${pending.borrowerName} के लिए यह प्रतीक्षारत लोन निश्चित अवधि (फिक्स्ड) वाला है (अंतिम तिथि $due)। इसे ऐसे ही रखें या बदलें?",
                            ),
                            choices,
                        )
                    }
                }

                if (isAskingSimpleOrCompound(userText)) {
                    val isComp = pending.calculationType == InterestCalculationType.COMPOUND
                    val choices = if (isComp) {
                        listOf(
                            Choice(AiStrings.tr(hi, "Keep Compound (${pending.compounding.name.lowercase()})", "चक्रवृद्धि ही रखें"), basePending),
                            Choice(AiStrings.tr(hi, "Switch to Simple interest", "साधारण ब्याज करें"), basePending.copy(entities = basePending.entities.copy(interestType = InterestCalculationType.SIMPLE, compounding = null))),
                        )
                    } else {
                        listOf(
                            Choice(AiStrings.tr(hi, "Keep Simple interest", "साधारण ब्याज ही रखें"), basePending),
                            Choice(AiStrings.tr(hi, "Switch to Compound (monthly)", "चक्रवृद्धि (मासिक) करें"), basePending.copy(entities = basePending.entities.copy(interestType = InterestCalculationType.COMPOUND, compounding = CompoundingFrequency.MONTHLY))),
                            Choice(AiStrings.tr(hi, "Switch to Compound (yearly)", "चक्रवृद्धि (वार्षिक) करें"), basePending.copy(entities = basePending.entities.copy(interestType = InterestCalculationType.COMPOUND, compounding = CompoundingFrequency.YEARLY))),
                        )
                    }
                    return Understanding.Clarify(
                        AiStrings.tr(
                            hi,
                            if (isComp) "This pending loan for ${pending.borrowerName} uses Compound interest (${pending.compounding.name.lowercase()}). Keep compound or switch to simple?"
                            else "This pending loan for ${pending.borrowerName} uses Simple interest. Keep simple or switch to compound?",
                            if (isComp) "${pending.borrowerName} के इस प्रतीक्षारत लोन में चक्रवृद्धि ब्याज लागू है। इसे ऐसे ही रखें या साधारण ब्याज करें?"
                            else "${pending.borrowerName} के इस प्रतीक्षारत लोन में साधारण ब्याज लागू है। इसे ऐसे ही रखें या चक्रवृद्धि ब्याज करें?",
                        ),
                        choices,
                    )
                }

                // If user asks future projection on this unconfirmed loan for a new borrower (or explicitly references "this loan"), compute via Stage 2 calculator without saving.
                val mentionsPendingBorrowerOrThis = NameMatcher.mentionsBorrower(userText, pending.borrowerName) || REFERENCES_THIS_LOAN_CUE.containsMatchIn(userText)
                val targetDate = resolveTextDate(userText) ?: i.entities.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                if (mentionsPendingBorrowerOrThis &&
                    (looksLikeInterestQuery(userText) || looksLikeBalanceQuery(userText)) &&
                    targetDate != null &&
                    !targetDate.isBefore(lending) &&
                    !looksLikeCreateLoanStatement(userText)
                ) {
                    val money = Money.ofPaise(pending.principalPaise)
                    val cfg = InterestConfiguration(
                        id = "preview",
                        calculationType = pending.calculationType,
                        rate = BigDecimal(pending.rate),
                        ratePeriod = pending.ratePeriod,
                        customPeriodDays = pending.customPeriodDays,
                        compoundingFrequency = pending.compounding,
                        effectiveDate = lending,
                        createdAt = Instant.EPOCH,
                    )
                    val tmpLoan = Loan(
                        id = "preview",
                        borrowerId = pending.borrowerId ?: "preview",
                        principal = money,
                        lendingDate = lending,
                        loanType = pending.loanType,
                        maturityDate = pending.maturityDate?.let(LocalDate::parse),
                        interestConfigurationId = cfg.id,
                        status = LoanStatus.ACTIVE,
                        createdAt = Instant.EPOCH,
                        updatedAt = Instant.EPOCH,
                    )
                    val bal = LoanBalanceCalculator.calculate(LoanSnapshot(tmpLoan, listOf(cfg), emptyList()), targetDate).getOrNull()
                    if (bal != null) {
                        return Understanding.Reply(
                            AiStrings.tr(
                                hi,
                                "If you confirm this loan for ${pending.borrowerName}, by ${DateFormatter.format(targetDate)} the total owed would be ${bal.totalOutstanding.formatInr()} (${bal.outstandingPrincipal.formatInr()} principal + ${bal.totalInterest.formatInr()} interest). Tap Confirm above when you're ready to save it.",
                                "यदि आप ${pending.borrowerName} का यह लोन कन्फर्म करते हैं, तो ${DateFormatter.format(targetDate, true)} तक कुल बकाया ${bal.totalOutstanding.formatInr()} होगा (मूलधन ${bal.outstandingPrincipal.formatInr()} + ब्याज ${bal.totalInterest.formatInr()})। सेव करने के लिए ऊपर Confirm दबाएँ।",
                            ),
                        )
                    }
                }

                // Direct modification to the pending CreateLoanAction (e.g. "make it fixed for 6 months", "due 1 June 2027", "open ended", "compound monthly", "change rate to 4%").
                val isShortConditionOrEdit = !looksLikeCreateLoanStatement(userText) && (
                    i.intent == IntentType.EDIT_LOAN ||
                        REFERENCES_THIS_LOAN_CUE.containsMatchIn(userText) ||
                        parseLoanTypeFromText(userText) != null ||
                        parseInterestTypeFromText(userText) != null ||
                        parseCompoundingFromText(userText) != null ||
                        extractLoanDueDateFromText(userText, lending) != null ||
                        (looksLikeEditRequest(userText) && (i.entities.rate != null || i.entities.principalPaise != null || i.entities.amountPaise != null || extractRateFromText(userText) != null || extractExplicitRupeesPaise(userText) != null)) ||
                        ((i.intent == IntentType.CLARIFICATION_REQUIRED || i.intent == IntentType.UNKNOWN_INTENT || i.intent == IntentType.GENERAL_QUESTION) && looksLikeLoanTermFollowUp(userText, recentTurns))
                    )
                if (isShortConditionOrEdit) {
                    val newMaturity = i.entities.maturityDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                        ?: extractLoanDueDateFromText(userText, lending)
                    val parsedType = parseLoanTypeFromText(userText) ?: i.entities.loanType
                    val newType = when {
                        parsedType == LoanType.OPEN_ENDED && newMaturity == null -> LoanType.OPEN_ENDED
                        newMaturity != null -> LoanType.FIXED_TERM
                        parsedType != null -> parsedType
                        else -> basePending.entities.loanType
                    }
                    val finalMaturity = when {
                        parsedType == LoanType.OPEN_ENDED && newMaturity == null -> null
                        newMaturity != null -> newMaturity.toString()
                        parsedType == LoanType.FIXED_TERM && pending.maturityDate == null -> null
                        else -> basePending.entities.maturityDate
                    }
                    val newRatePair = extractRateFromText(userText)
                    val newCalc = parseInterestTypeFromText(userText) ?: i.entities.interestType ?: basePending.entities.interestType
                    val newComp = parseCompoundingFromText(userText) ?: i.entities.compounding ?: basePending.entities.compounding
                    val newPrincipal = i.entities.principalPaise ?: i.entities.amountPaise
                        ?: if (looksLikeEditRequest(userText) || extractExplicitRupeesPaise(userText) != null && !userTextContainsRateOrDateOnly(userText)) extractExplicitRupeesPaise(userText) else null
                    val updated = basePending.copy(
                        entities = basePending.entities.copy(
                            principalPaise = newPrincipal ?: basePending.entities.principalPaise,
                            rate = i.entities.rate ?: newRatePair?.first ?: basePending.entities.rate,
                            ratePeriod = i.entities.ratePeriod ?: newRatePair?.second ?: basePending.entities.ratePeriod,
                            interestType = newCalc,
                            compounding = if (newCalc == InterestCalculationType.SIMPLE) null else newComp,
                            loanType = newType,
                            maturityDate = finalMaturity,
                        ),
                    )
                    return createLoan(updated, userText, pendingProposal = null, hi = hi)
                }
            }
            is RecordRepaymentAction -> {
                val basisOverride = i.entities.interestBasis ?: parsePrincipalBasisFromText(userText)
                val amtOverride = i.entities.amountPaise ?: i.entities.principalPaise
                val looksLikeModifyPending = basisOverride != null ||
                    ((i.intent == IntentType.EDIT_LOAN || looksLikeEditRequest(userText) || REFERENCES_THIS_LOAN_CUE.containsMatchIn(userText)) &&
                        (amtOverride != null || i.entities.date != null || resolveExplicitPastOrTodayDateFromText(userText, "") != null))
                if (looksLikeModifyPending) {
                    val updated = pending.toInterpretation().let { base ->
                        val d = i.entities.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                            ?: extractExplicitDateInReply(userText, recentTurns)
                        base.copy(
                            entities = base.entities.copy(
                                amountPaise = amtOverride ?: base.entities.amountPaise,
                                date = d?.toString() ?: base.entities.date,
                                interestBasis = basisOverride ?: base.entities.interestBasis,
                            ),
                        )
                    }
                    return recordRepayment(updated, userText, recentTurns, hi)
                }
            }
            is EditLoanAction -> {
                if (i.intent == IntentType.EDIT_LOAN && (i.entities.borrowerName == null || NameMatcher.mentionsBorrower(userText, pending.borrowerName) || REFERENCES_THIS_LOAN_CUE.containsMatchIn(userText))) {
                    val base = pending.toInterpretation()
                    val merged = base.copy(
                        entities = base.entities.copy(
                            principalPaise = i.entities.principalPaise ?: i.entities.amountPaise ?: base.entities.principalPaise,
                            rate = i.entities.rate ?: base.entities.rate,
                            ratePeriod = i.entities.ratePeriod ?: base.entities.ratePeriod,
                            maturityDate = i.entities.maturityDate ?: base.entities.maturityDate,
                            loanType = i.entities.loanType ?: base.entities.loanType,
                        ),
                    )
                    return editLoan(merged, userText, hi)
                }
            }
            is AddBorrowerAction -> Unit
        }
        return null
    }

    private suspend fun hasDifferentExistingBorrower(userText: String, pending: ProposedAction): Boolean {
        val pendingName = when (pending) {
            is CreateLoanAction -> pending.borrowerName
            is RecordRepaymentAction -> pending.borrowerName
            is EditLoanAction -> pending.borrowerName
            is AddBorrowerAction -> pending.name
        }
        val active = ledger.portfolio().borrowers.filter { !it.borrower.isArchived }
        return active.any {
            NameMatcher.mentionsBorrower(userText, it.borrower.name) &&
                NameMatcher.normalize(it.borrower.name) != NameMatcher.normalize(pendingName)
        }
    }

    private fun handleGeneralOrUnclear(i: Interpretation, userText: String, clarify: Boolean, hi: Boolean): Understanding {
        val raw = if (clarify) i.clarificationQuestion else i.reply
        val echoed = raw != null && isEchoOfUser(raw, userText)
        if (echoed || clarify || i.intent == IntentType.UNKNOWN_INTENT || raw.isNullOrBlank()) {
            answerLendingConceptIfRelevant(userText, hi)?.let { return Understanding.Reply(it) }
        }
        return if (clarify) {
            val safeQuestion = if (raw == null || echoed) {
                AiStrings.tr(
                    hi,
                    "Could you share a few more details — for example, the borrower's name, amount, and whether it's a loan or repayment?",
                    "कृपया थोड़ा और विवरण दें — जैसे उधारकर्ता का नाम, राशि, और क्या यह नया लोन है या भुगतान?",
                )
            } else {
                raw
            }
            Understanding.Clarify(safeQuestion)
        } else {
            val safeReply = if (raw == null || echoed) {
                AiStrings.tr(
                    hi,
                    "I can help with your lending records: adding borrowers, recording loans (open-ended or fixed-term) and repayments, or checking balances and interest.",
                    "मैं आपके उधार के रिकॉर्ड में मदद कर सकता हूँ: उधारकर्ता जोड़ना, लोन (ओपन-एंडेड या फिक्स्ड) और भुगतान दर्ज करना, और बकाया व ब्याज बताना।",
                )
            } else {
                raw
            }
            Understanding.Reply(safeReply)
        }
    }

    private fun answerLendingConceptIfRelevant(userText: String, hi: Boolean): String? {
        if (userText.isBlank()) return null
        if (isAskingOpenEndedOrFixed(userText)) {
            return AiStrings.tr(
                hi,
                "In Daraza, an Open-ended loan has no fixed due date and continues accruing interest until settled. A Fixed-term loan has a specific repayment due date, after which any unpaid balance is marked overdue.",
                "Daraza में, ओपन-एंडेड लोन की कोई तय अंतिम तिथि नहीं होती और चुकता होने तक ब्याज जुड़ता रहता है। फिक्स्ड (निश्चित अवधि) लोन की एक तय अंतिम तिथि होती है, जिसके बाद बकाया राशि अवधि-पार मानी जाती है।",
            )
        }
        if (isAskingSimpleOrCompound(userText)) {
            return AiStrings.tr(
                hi,
                "Simple interest applies only on the principal amount. Compound interest periodically adds accrued interest to the balance (monthly, quarterly, or yearly) so future interest accrues on the combined amount.",
                "साधारण ब्याज केवल मूलधन पर लगता है। चक्रवृद्धि ब्याज में तय अवधि (मासिक, तिमाही या वार्षिक) पर ब्याज जुड़कर कुल राशि पर आगे ब्याज लगता है।",
            )
        }
        if (userText.contains("partial", ignoreCase = true) && (userText.contains("interest", ignoreCase = true) || userText.contains("full", ignoreCase = true))) {
            return AiStrings.tr(
                hi,
                "When a borrower makes a partial payment in Daraza, payment covers accrued interest first and the rest reduces principal. You can choose whether ongoing interest continues on the remaining balance or the full original amount.",
                "आंशिक भुगतान होने पर पहले बकाया ब्याज चुकता होता है और बाकी राशि मूलधन घटाती है। इसके बाद आप चुन सकते हैं कि आगे का ब्याज बकाया मूलधन पर लगे या पूरी मूल राशि पर।",
            )
        }
        return null
    }

    private suspend fun mergeCreateLoanContext(
        i: Interpretation,
        userText: String,
        recentTurns: List<String>,
    ): Interpretation {
        val e = i.entities
        var borrowerName = e.borrowerName?.let { stripSpeakerWords(it) }
        var resolvedBorrowerId = i.resolvedBorrowerId
        var principalPaise = e.principalPaise ?: e.amountPaise
        var rate = e.rate
        var ratePeriod = e.ratePeriod
        var interestType = e.interestType
        var compounding = e.compounding
        var loanType = e.loanType
        var maturityDate = e.maturityDate
        var lendingDate = e.date
        val parsedLending = lendingDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        // If a misclassified query placed a future due date into `date`, treat it as maturityDate rather than lendingDate.
        if (parsedLending != null && parsedLending.isAfter(ledger.today) && i.intent != IntentType.CREATE_LOAN) {
            if (maturityDate == null) maturityDate = parsedLending.toString()
            lendingDate = null
        }
        val baseDate = lendingDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?.takeIf { !it.isAfter(ledger.today) } ?: ledger.today

        if (userText.isNotBlank() && looksLikeCreateLoanStatement(userText)) {
            // A small model often garbles figures. What the user typed is the source of truth: an amount or rate written
            // in the message replaces whatever the model returned.
            if (!userTextContainsRateOrDateOnly(userText)) extractExplicitRupeesPaise(userText)?.let { principalPaise = it }
            extractRateFromText(userText)?.let { (r, p) ->
                rate = r
                if (p != null) ratePeriod = p
            }
        }
        if (userText.isNotBlank()) {
            if (loanType == null) loanType = parseLoanTypeFromText(userText)
            val textDue = extractLoanDueDateFromText(userText, baseDate)
            if (textDue != null) {
                maturityDate = textDue.toString()
                loanType = LoanType.FIXED_TERM
            }
            if (rate == null || ratePeriod == null) {
                extractRateFromText(userText)?.let { (r, p) ->
                    if (rate == null) rate = r
                    if (ratePeriod == null && p != null) ratePeriod = p
                }
                if (ratePeriod == null) ratePeriod = parseRatePeriodOnlyFromText(userText)
            }
            if (interestType == null) interestType = parseInterestTypeFromText(userText)
            if (compounding == null) compounding = parseCompoundingFromText(userText)
            if (principalPaise == null && !userTextContainsRateOrDateOnly(userText)) {
                principalPaise = extractExplicitRupeesPaise(userText)
            }
            if (borrowerName == null && resolvedBorrowerId == null) {
                val rec = recoverExplicitBorrower(Interpretation(IntentType.CREATE_LOAN), userText)
                borrowerName = rec.entities.borrowerName
                resolvedBorrowerId = rec.resolvedBorrowerId
                if (borrowerName == null && resolvedBorrowerId == null) {
                    borrowerName = extractBorrowerNameFromLoanText(userText)
                }
            }
            if (lendingDate != null && maturityDate == lendingDate) {
                lendingDate = null
            }
        }

        if (isContinuingCreateLoanConversation(userText, recentTurns)) {
            for (turn in recentTurns) {
                if (turn.isBlank()) continue
                val isAssistantPrompt = looksLikeCreateLoanClarificationMessage(turn)
                val isUserLoanTurn = looksLikeCreateLoanStatement(turn) || looksLikeLoanTermFollowUp(turn, emptyList())
                if (!isAssistantPrompt && !isUserLoanTurn) break
                if (borrowerName == null && resolvedBorrowerId == null) {
                    val rec = recoverExplicitBorrower(Interpretation(IntentType.CREATE_LOAN), turn)
                    borrowerName = rec.entities.borrowerName ?: extractBorrowerNameFromLoanText(turn)
                    resolvedBorrowerId = rec.resolvedBorrowerId
                }
                if (!isAssistantPrompt || !turn.contains("for example", ignoreCase = true)) {
                    if (principalPaise == null && !userTextContainsRateOrDateOnly(turn)) {
                        extractExplicitRupeesPaise(turn)?.let { principalPaise = it }
                    }
                    if (maturityDate == null && !isAssistantPrompt) {
                        extractLoanDueDateFromText(turn, baseDate)?.let {
                            maturityDate = it.toString()
                            loanType = LoanType.FIXED_TERM
                        }
                    }
                }
                if (rate == null || ratePeriod == null) {
                    extractRateFromText(turn)?.let { (r, p) ->
                        if (rate == null) rate = r
                        if (ratePeriod == null && p != null) ratePeriod = p
                    }
                    if (ratePeriod == null && !isAssistantPrompt) ratePeriod = parseRatePeriodOnlyFromText(turn)
                }
                if (interestType == null && !isAssistantPrompt) interestType = parseInterestTypeFromText(turn)
                if (compounding == null && !isAssistantPrompt) compounding = parseCompoundingFromText(turn)
                if (loanType == null && !isAssistantPrompt) loanType = parseLoanTypeFromText(turn)
                if (loanType == null && turn.contains("fixed-term loan due", ignoreCase = true)) {
                    loanType = LoanType.FIXED_TERM
                }
            }
        }

        return i.copy(
            intent = IntentType.CREATE_LOAN,
            entities = e.copy(
                borrowerName = borrowerName,
                principalPaise = principalPaise,
                amountPaise = null,
                rate = rate,
                ratePeriod = ratePeriod,
                interestType = interestType,
                compounding = compounding,
                loanType = loanType,
                maturityDate = maturityDate,
                date = lendingDate,
            ),
            resolvedBorrowerId = resolvedBorrowerId,
        )
    }

    private fun extractExplicitDateInReply(userText: String, recentTurns: List<String>): LocalDate? {
        if (userText.isBlank()) return null
        return resolveExplicitPastOrTodayDateFromText(userText, recentTurns.firstOrNull().orEmpty())
    }

    private fun extractLoanDueDateFromText(userText: String, baseDate: LocalDate): LocalDate? {
        if (userText.isBlank()) return null
        DUE_CLAUSE_CUE.find(userText)?.groupValues?.getOrNull(1)?.let { clause ->
            STANDALONE_DURATION.find(clause)?.let { dm ->
                return addDuration(baseDate, dm.groupValues[1].toLongOrNull(), dm.groupValues[2])
            }
            resolveTextDate(clause)?.let { d -> if (d.isAfter(baseDate)) return d }
        }
        STANDALONE_DURATION.find(userText)?.let { dm ->
            return addDuration(baseDate, dm.groupValues[1].toLongOrNull(), dm.groupValues[2])
        }
        HINDI_RELATIVE_DURATION_IN_TEXT.find(userText)?.let { hm ->
            val count = hm.groupValues[1].toLongOrNull()
            return addDuration(baseDate, count, hm.groupValues[2])
        }
        val textDate = resolveTextDate(userText)
        if (textDate != null && textDate.isAfter(baseDate)) return textDate
        return null
    }

    companion object {
        /** Sentinel for "the user chose to add a new borrower". */
        const val NEW_BORROWER = "new"
        /** Sentinel for "the user explicitly chose to create a new loan rather than edit an existing one". */
        const val NEW_LOAN = "new_loan"
        /** Sentinel for updating the active unconfirmed pending proposal in place. */
        const val UPDATE_PENDING = "update_pending"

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
        private val LOAN_DETAILS_CUE = Regex(
            """\b(when\s+(?:did|was|were)|which date|what date|loan date|lending date|took\s+(?:a\s+|the\s+)?loans?|take\s+(?:a\s+|the\s+)?loans?|taken\s+(?:a\s+|the\s+)?loans?|kab\s+loan|loan\s+kab|kab\s+diya|kab\s+liya|kab\s+liye|kab\s+udhaar|udhaar\s+kab|tarikh|tareekh|loan details)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val LOAN_DETAILS_HINDI = listOf("कब लोन", "लोन कब", "कब दिया", "कब लिया", "कब उधार", "तारीख")
        private val REPAYMENT_HISTORY_CUE = Regex(
            """\b(repayment history|paid back|repaid|repayments?\b|wapas\s+kiya|wapas\s+kiye|kitna\s+chukaya|kitna\s+wapas|ne\s+kitna\s+(wapas|vapas))\b""",
            RegexOption.IGNORE_CASE,
        )
        private val REPAYMENT_HISTORY_HINDI = listOf("कितना चुकाया", "कितना वापस", "भुगतान इतिहास")
        private val BALANCE_QUERY_CUE = Regex(
            """\b(owe|owes|owed|outstanding|baaki|baki|balance|kitna\s+dena|kitna\s+milega|kitna\s+lena|kitna\s+(dega|degi|dene)|paisa\s+bahar)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val BALANCE_QUERY_HINDI = listOf("बकाया", "कितना देना", "कितना बाकी")
        private val MONTHLY_SUMMARY_EXPLICIT_CUE = Regex(
            """\b(monthly summary|this month|last month|is mahine|pichle mahine)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val MONTHLY_SUMMARY_HINDI = listOf("मासिक", "इस महीने", "पिछले महीने")
        private val ALL_LOANS_CUE = Regex("""\b(in total|total of|all loans|both loans|all borrowers|both borrowers|both of them|both|everyone|everybody|overall|altogether|combined|sabka|sabhi|dono loan|dono|kul)\b""", RegexOption.IGNORE_CASE)
        private val ALL_LOANS_HINDI = listOf("सबका", "दोनों लोन", "दोनों", "कुल", "सभी लोन")
        private val INTEREST_QUERY_CUE = Regex("""\b(interest|intrest|interst|intarest|intrst|byaj|byaaj|byaaz|vyaj|vyaaj|biyaj)\b""", RegexOption.IGNORE_CASE)
        private val INTEREST_QUERY_HINDI = listOf("ब्याज")
        private val NON_INTEREST_SWITCH_CUE = Regex("""\b(total|principal|owe|owed|repayment|repayments|lent|overdue|monthly summary|transaction history|transactions)\b""", RegexOption.IGNORE_CASE)
        private val FOLLOW_UP_PREFIX_CUE = Regex("""^(what about|how about|and |aur |or |for |till |by |what if|then )""", RegexOption.IGNORE_CASE)
        private val YEAR_IN_TEXT = Regex("""\b20\d{2}\b""")
        private val MONTH_WITHOUT_YEAR_IN_TEXT = Regex(
            """\b(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?|जनवरी|फ़रवरी|फरवरी|मार्च|अप्रैल|मई|जून|जुलाई|अगस्त|सितंबर|अक्टूबर|नवंबर|दिसंबर)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val PERSON_PRONOUN = Regex(
            """\b(he|him|his|she|her|hers|they|them|their|uska|uski|uske|unse|unka|unki|unke|inhe|unhe|isse)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val PERSON_PRONOUN_HINDI = listOf("उसका", "उसकी", "उसके", "उनसे", "उनका", "उनकी", "उनके", "इसका", "इसकी")
        private val ISO_DATE_IN_TEXT = Regex("""\b\d{4}-\d{2}-\d{2}\b""")
        private val MONTH_YEAR_IN_TEXT = Regex(
            """\b(?:(first|second|third|fourth|fifth|tenth|fifteenth|twentieth|[0-3]?\d)(?:st|nd|rd|th)?\s+(?:of\s+)?)?(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\s*,?\s*(20\d{2})\b""",
            RegexOption.IGNORE_CASE,
        )
        private val DAY_MONTH_WITHOUT_YEAR_IN_TEXT = Regex(
            """\b(first|second|third|fourth|fifth|tenth|fifteenth|twentieth|[0-3]?\d)(?:st|nd|rd|th)?\s+(?:of\s+)?(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val HINDI_DAY_MONTH_WITHOUT_YEAR_IN_TEXT = Regex(
            """([0-3]?\d)\s+(जनवरी|फ़रवरी|फरवरी|मार्च|अप्रैल|मई|जून|जुलाई|अगस्त|सितंबर|अक्टूबर|नवंबर|दिसंबर)""",
        )
        private val HINDI_MONTH_YEAR_IN_TEXT = Regex(
            """(?:([0-3]?\d)\s+)?(जनवरी|फ़रवरी|फरवरी|मार्च|अप्रैल|मई|जून|जुलाई|अगस्त|सितंबर|अक्टूबर|नवंबर|दिसंबर)\s*,?\s*(20\d{2})""",
        )
        private val RELATIVE_DURATION_IN_TEXT = Regex(
            """\b(?:after|in|within|by)\s+(\d{1,2})\s+(days?|weeks?|months?|years?)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val DURATION_LATER_IN_TEXT = Regex(
            """\b(\d{1,2})\s+(days?|weeks?|months?|years?)\s+(?:later|after|from now)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val HINDI_RELATIVE_DURATION_IN_TEXT = Regex(
            """(\d{1,2})\s+(दिन|सप्ताह|हफ्ते|हफ्ता|महीने|महीना|माह)\s*(?:के\s+)?बाद""",
        )
        private val TODAY_CUE = Regex("""\b(today|aaj)\b""", RegexOption.IGNORE_CASE)
        private val TODAY_HINDI = listOf("आज")
        private val TOMORROW_CUE = Regex("""\b(tomorrow|kal)\b""", RegexOption.IGNORE_CASE)
        private val TOMORROW_HINDI = listOf("कल")
        private val DAY_AFTER_TOMORROW_CUE = Regex("""\b(day after tomorrow|parso)\b""", RegexOption.IGNORE_CASE)
        private val DAY_AFTER_TOMORROW_HINDI = listOf("परसों")
        private val NEXT_MONTH_CUE = Regex("""\b(next month|agle mahine)\b""", RegexOption.IGNORE_CASE)
        private val NEXT_MONTH_HINDI = listOf("अगले महीने", "अगले माह")
        private val END_OF_NEXT_MONTH_CUE = Regex("""\bend of next month\b""", RegexOption.IGNORE_CASE)
        private val END_OF_NEXT_MONTH_HINDI = listOf("अगले महीने के अंत")
        private val END_OF_THIS_MONTH_CUE = Regex("""\bend of (?:this )?month\b""", RegexOption.IGNORE_CASE)
        private val END_OF_THIS_MONTH_HINDI = listOf("इस महीने के अंत")
        private val DATE_HINT_CUE = Regex("""\b(\d{4}|jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec|today|tomorrow|next|month|week|day|year)\b""", RegexOption.IGNORE_CASE)
        private val DATE_HINT_HINDI = listOf("आज", "कल", "परसों", "महीने", "माह", "दिन", "सप्ताह", "साल", "जनवरी", "फ़रवरी", "फरवरी", "मार्च", "अप्रैल", "मई", "जून", "जुलाई", "अगस्त", "सितंबर", "अक्टूबर", "नवंबर", "दिसंबर")
        private val HYPOTHETICAL_CONDITION_CUE = Regex(
            """\b(what\s+if|suppose|assuming|in\s+case|partial\s+payment|part\s+payment|half\s+payment|maan\s+lo|man\s+lo)\b|\b(?:if|agar)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val HYPOTHETICAL_HINDI = listOf("क्या अगर", "अगर ", "यदि ", "मान लो", "मान लीजिए", "पार्शियल पेमेंट", "आंशिक भुगतान")
        private val REPAYMENT_ACTION_CUE = Regex(
            """\b(pay|pays|paid|payment|partial|return|returns|returned|repay|repays|repaid|settle|clear|wapas|vapas|lauta|lotaya|chukaya|chuka|jama|dega|degi|deti|de\s+de|de\s+diya)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val REPAYMENT_ACTION_HINDI = listOf("लौटा", "वापस", "चुका", "भुगतान", "पेमेंट", "जमा", "देगा", "देगी", "दे दे", "दिया तो", "देती")
        private val LEND_WORD_CUE = Regex("""\b(lend|lends|lent|udhaar|borrow|borrower)\b""", RegexOption.IGNORE_CASE)
        private val WHAT_IF_ASSISTANT_CUE = listOf(
            "when would the payment be made",
            "यह भुगतान कब होगा",
            "how much would",
            "कितना भुगतान करेंगे",
            "should future interest be on the remaining balance",
            "बकाया मूलधन पर लगना चाहिए या पूरी मूल राशि पर",
            "what-if preview",
            "अनुमान (कुछ सेव नहीं हुआ)",
        )
        private val LEDGER_SUMMARY_MESSAGE_CUE = listOf(
            "if fixed-term loan(s) are repaid on their due date",
            "if fixed-term loan(s) close on their due date",
            "assuming no repayments before then",
            "is projected",
            "still owed to you",
            "यदि नियत अवधि वाला लोन देय तिथि पर चुकाया जाता है",
            "यदि नियत अवधि वाला लोन देय तिथि पर बंद हो जाता है",
            "यदि बीच में कोई भुगतान न हो",
            "अनुमानित हैं",
            "ब्याज बनेगा",
        )
        private val REPAYMENT_ASSISTANT_CUE = listOf(
            "on which date did",
            "किस तारीख को दिए",
            "should interest be calculated on the remaining balance",
            "आगे ब्याज बकाया मूलधन पर लगना चाहिए",
        )
        private val YESTERDAY_CUE = Regex("""\b(yesterday|kal)\b""", RegexOption.IGNORE_CASE)
        private val YESTERDAY_HINDI = listOf("कल")
        private val VAGUE_MONTH_NO_DAY_CUE = Regex(
            """\b(?:this|last|current|previous|isi|is|pichle)\s+mahine\b|\b(?:this|last)\s+month\b""",
            RegexOption.IGNORE_CASE,
        )
        private val VAGUE_MONTH_NO_DAY_HINDI = listOf("इस महीने", "इसी महीने", "पिछले महीने", "इस माह", "पिछले माह")
        private val EXPLICIT_REPAY_HINGLISH = Regex(
            """\bne\b(?:\s+mujhe|\s+mere\s+ko)?\b.*\b(?:diye|diya|di|wapas|vapas|lauta|lotaya|lotaye|chukaya|chukaye|jama|paid|returned|repaid)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val EXPLICIT_REPAY_HINDI = Regex("""ने(?:\s+मुझे)?.*(?:दिए|दिया|दी|लौटा|वापस|चुका|जमा)""")
        private val EXPLICIT_REPAY_ENGLISH = Regex("""\b(?:paid|returned|repaid|gave\s+back)\b""", RegexOption.IGNORE_CASE)
        private val QUESTION_START_OR_INTERROGATIVE = Regex(
            """\b(?:when|did|how\s+much|kitna|kitne|kitni|kab|kya)\b|\?""",
            RegexOption.IGNORE_CASE,
        )
        private val FULL_BASIS_CUE = Regex("""\b(full|entire|whole|original|pura|poora|puri|poori)\b""", RegexOption.IGNORE_CASE)
        private val FULL_BASIS_HINDI = listOf("पूरा", "पूरी", "कुल राशि", "मूल राशि")
        private val REMAINING_BASIS_CUE = Regex("""\b(remaining(?:\s+balance)?|partial(?:\s+amount)?|rest|reduced|baki|baaki|bacha|bache)\b""", RegexOption.IGNORE_CASE)
        private val REMAINING_BASIS_HINDI = listOf("बकाया", "बाकी", "शेष", "बचे")
        private val ANY_DURATION_TOKEN = Regex(
            """\b\d{1,2}\s*(?:days?|weeks?|months?|years?|din|hafte|mahine|mahina|saal|दिन|सप्ताह|हफ्ते|हफ्ता|महीने|महीना|माह|साल)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val STANDALONE_DURATION = Regex(
            """\b(\d{1,2})\s*(days?|weeks?|months?|years?|mahine|mahina|saal|दिन|सप्ताह|हफ्ते|हफ्ता|महीने|महीना|माह|साल)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val DUE_CLAUSE_CUE = Regex(
            """\b(?:till|until|due(?:\s+on)?|before|for|repay(?:ment)?(?:\s+in|\s+on|\s+by)?|return(?:\s+it(?:\s+to\s+me)?)?(?:\s+on|\s+by|\s+in|\s+after)?)\s+(.+)$""",
            RegexOption.IGNORE_CASE,
        )
        private val OPEN_ENDED_TEXT_CUE = Regex(
            """\b(open[- ]?ended|open loan|no fixed(?:\s+due)?\s+date|no due date|without due date|anytime)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val OPEN_ENDED_HINDI = listOf("ओपन-एंडेड", "ओपन एंडेड", "कोई तय तिथि नहीं", "कोई अंतिम तिथि नहीं", "बिना अंतिम तिथि")
        private val FIXED_TERM_TEXT_CUE = Regex(
            """\b(fixed[- ]?term|fixed loan|fixed due|make it fixed|it'?s fixed|only fixed)\b|\bfixed\b""",
            RegexOption.IGNORE_CASE,
        )
        private val FIXED_TERM_HINDI = listOf("निश्चित अवधि", "फिक्स्ड")
        private val OPEN_OR_FIXED_WORD_CUE = Regex(
            """\b(open[- ]?ended|open loan|fixed[- ]?term|fixed loan|fixed|loan type|due date)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val SIMPLE_OR_COMPOUND_CUE = Regex(
            """\b(simple|compound|compounding|चक्रवृद्धि|साधारण)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val INTERROGATIVE_CUE = Regex(
            """\b(is this|is it|are these|what type|which type|which loan|what is|how does|or a|or not|kya yeh|kya ye|ya )\b|\?""",
            RegexOption.IGNORE_CASE,
        )
        private val REFERENCES_THIS_LOAN_CUE = Regex(
            """\b(this loan|the loan|it\b|pending loan|pending proposal|is loan|ye loan|yeh loan)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val ENGLISH_LEND_VERB = Regex(
            """\b(?:i\s+lent|lent\s+[a-z]|lend\s+[a-z]|gave\s+[a-z].*\b(?:loan|rupees|rs|₹|interest)|create\s+(?:a\s+)?loan|add\s+(?:a\s+)?loan)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val HINGLISH_LEND_CUE = Regex("""\bko\b.*\b(?:udhaar|udhar|loan)\b|\bko\b.*\b(?:diye|diya)\b""", RegexOption.IGNORE_CASE)
        private val HINDI_LEND_CUE = Regex("""को.*(?:उधार|लोन|दिए|दिया)""")
        private val QUERY_ABOUT_LOAN_CUE = Regex(
            """\b(?:when\s+did|did\s+\w+\s+take|took\s+(?:a\s+)?loan|how\s+much|is\s+this|what\s+is|who\s+owes|kitna|kitne|kitni|kab)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val RATE_EXTRACT_REGEX = Regex(
            """(\d+(?:\.\d+)?)\s*(?:%|percent|प्रतिशत)\s*(?:interest\s*)?(?:(?:per|a|every)\s*(day|week|month|quarter|half[- ]?year|year|annum)|(daily|weekly|monthly|quarterly|half[- ]?yearly|yearly|annual|mahine|mahina|saalana|rozana|hafte|प्रति माह|प्रति वर्ष|प्रति सप्ताह|प्रति दिन))?""",
            RegexOption.IGNORE_CASE,
        )
        private val COMPOUND_CUE = Regex("""\b(compound|compounding|चक्रवृद्धि)\b""", RegexOption.IGNORE_CASE)
        private val SIMPLE_CUE = Regex("""\b(simple|साधारण)\b""", RegexOption.IGNORE_CASE)
        private val CREATE_LOAN_ASSISTANT_CUE = listOf(
            "how much money would you like to lend",
            "कितना पैसा उधार देना चाहते हैं",
            "what interest rate should i use for",
            "पर क्या ब्याज दर रखनी है",
            "per month, per year, per week or per day",
            "प्रति माह, प्रति वर्ष, प्रति सप्ताह या प्रति दिन",
            "how often should the interest be added",
            "ब्याज कितनी बार जोड़ा जाए",
            "open-ended or a fixed-term loan",
            "ओपन-एंडेड है या निश्चित अवधि",
            "fixed-term loan due for repayment",
            "फिक्स्ड लोन कब तक चुकाना है",
            "when is this loan",
        )
        private val BORROWER_FROM_LOAN_TEXT = Regex(
            """\b(?:lent|lend|gave)\s+([A-Za-z\u0900-\u097F]{2,30}(?:\s+[A-Za-z\u0900-\u097F]{2,30})?)\s+(?:\d|₹|rs|rupees|on|at|for)\b|\bfor\s+([A-Za-z\u0900-\u097F]{2,30})'?s\b|\bis\s+([A-Za-z\u0900-\u097F]{2,30})'?s\b|\bwhen\s+is\s+([A-Za-z\u0900-\u097F]{2,30})'?s\b|\b([A-Za-z\u0900-\u097F]{2,30})\s+ko\b""",
            RegexOption.IGNORE_CASE,
        )
        private val NON_BORROWER_WORDS = setOf(
            "me", "him", "her", "them", "you", "us", "money", "loan", "fixed", "open", "this", "that", "the", "a", "an", "new", "some",
        )

        private fun parseDayToken(raw: String): Int? {
            val cleaned = raw.trim().lowercase()
            if (cleaned.isEmpty()) return null
            return cleaned.toIntOrNull() ?: when (cleaned) {
                "first" -> 1
                "second" -> 2
                "third" -> 3
                "fourth" -> 4
                "fifth" -> 5
                "tenth" -> 10
                "fifteenth" -> 15
                "twentieth" -> 20
                else -> null
            }
        }

        private fun looksLikeCreateLoanStatement(text: String): Boolean {
            if (text.isBlank()) return false
            if (HYPOTHETICAL_CONDITION_CUE.containsMatchIn(text) && !ENGLISH_LEND_VERB.containsMatchIn(text)) return false
            if (QUERY_ABOUT_LOAN_CUE.containsMatchIn(text) || text.trim().endsWith("?")) return false
            if (ENGLISH_LEND_VERB.containsMatchIn(text)) return true
            if ((HINGLISH_LEND_CUE.containsMatchIn(text) || HINDI_LEND_CUE.containsMatchIn(text)) &&
                !EXPLICIT_REPAY_HINGLISH.containsMatchIn(text) &&
                !EXPLICIT_REPAY_HINDI.containsMatchIn(text)
            ) return true
            return false
        }

        private fun looksLikeCreateLoanClarificationMessage(text: String): Boolean {
            val lower = text.lowercase()
            return CREATE_LOAN_ASSISTANT_CUE.any { lower.contains(it) }
        }

        private fun isContinuingCreateLoanConversation(userText: String, recentTurns: List<String>): Boolean {
            if (userText.isBlank() || recentTurns.isEmpty()) return false
            val prev = recentTurns.firstOrNull { it.isNotBlank() } ?: return false
            if (!looksLikeCreateLoanClarificationMessage(prev)) return false
            if (hasNewLoanCue(userText) || looksLikeCreateLoanStatement(userText)) return true
            if (looksLikeInterestQuery(userText) || looksLikeLoanDetailsQuery(userText) || looksLikeRepaymentHistoryQuery(userText)) return false
            return looksLikeLoanTermFollowUp(userText, recentTurns)
        }

        private fun looksLikeLoanTermFollowUp(userText: String, recentTurns: List<String>): Boolean {
            if (userText.isBlank()) return false
            if (parseLoanTypeFromText(userText) != null ||
                parseInterestTypeFromText(userText) != null ||
                parseCompoundingFromText(userText) != null ||
                parseRatePeriodOnlyFromText(userText) != null ||
                extractRateFromText(userText) != null ||
                extractExplicitRupeesPaise(userText) != null ||
                STANDALONE_DURATION.containsMatchIn(userText) ||
                userTextContainsDateHint(userText)
            ) return true
            return recentTurns.firstOrNull()?.let(::looksLikeCreateLoanClarificationMessage) == true &&
                userText.trim().split(Regex("\\s+")).size <= 5
        }

        private fun isAskingOpenEndedOrFixed(text: String): Boolean {
            if (text.isBlank()) return false
            val hasOpen = OPEN_ENDED_TEXT_CUE.containsMatchIn(text) || OPEN_ENDED_HINDI.any { text.contains(it) }
            val hasFixed = FIXED_TERM_TEXT_CUE.containsMatchIn(text) || FIXED_TERM_HINDI.any { text.contains(it) }
            if (hasOpen && hasFixed) return true
            return (OPEN_OR_FIXED_WORD_CUE.containsMatchIn(text) || OPEN_ENDED_HINDI.any { text.contains(it) } || FIXED_TERM_HINDI.any { text.contains(it) }) &&
                INTERROGATIVE_CUE.containsMatchIn(text)
        }

        private fun looksLikeExplicitChangeToLoanType(text: String): Boolean =
            text.isNotBlank() && EDIT_CUE.containsMatchIn(text) && !INTERROGATIVE_CUE.containsMatchIn(text)

        private fun isAskingSimpleOrCompound(text: String): Boolean =
            text.isNotBlank() && SIMPLE_OR_COMPOUND_CUE.containsMatchIn(text) && (INTERROGATIVE_CUE.containsMatchIn(text) || text.contains(" or ", true) || text.contains(" या "))

        private fun parseLoanTypeFromText(text: String): LoanType? {
            if (text.isBlank()) return null
            val hasOpen = OPEN_ENDED_TEXT_CUE.containsMatchIn(text) || OPEN_ENDED_HINDI.any { text.contains(it) }
            val hasFixed = FIXED_TERM_TEXT_CUE.containsMatchIn(text) || FIXED_TERM_HINDI.any { text.contains(it) }
            return when {
                hasOpen && !hasFixed -> LoanType.OPEN_ENDED
                hasFixed && !hasOpen -> LoanType.FIXED_TERM
                else -> null
            }
        }

        private fun parseInterestTypeFromText(text: String): InterestCalculationType? = when {
            text.isBlank() -> null
            COMPOUND_CUE.containsMatchIn(text) && !SIMPLE_CUE.containsMatchIn(text) -> InterestCalculationType.COMPOUND
            SIMPLE_CUE.containsMatchIn(text) && !COMPOUND_CUE.containsMatchIn(text) -> InterestCalculationType.SIMPLE
            else -> null
        }

        private fun parseCompoundingFromText(text: String): CompoundingFrequency? {
            if (text.isBlank()) return null
            val lower = text.lowercase()
            return when {
                lower.contains("daily") || text.contains("दैनिक") -> CompoundingFrequency.DAILY
                lower.contains("weekly") || text.contains("साप्ताहिक") -> CompoundingFrequency.WEEKLY
                lower.contains("half-yearly") || lower.contains("half yearly") || text.contains("छमाही") -> CompoundingFrequency.HALF_YEARLY
                lower.contains("quarterly") || text.contains("तिमाही") -> CompoundingFrequency.QUARTERLY
                lower.contains("monthly") || text.contains("मासिक") -> CompoundingFrequency.MONTHLY
                lower.contains("yearly") || lower.contains("annually") || text.contains("वार्षिक") -> CompoundingFrequency.YEARLY
                else -> null
            }
        }

        private fun parseRatePeriodOnlyFromText(text: String): InterestRatePeriod? {
            if (text.isBlank()) return null
            val trimmed = text.trim().lowercase()
            if (trimmed.split(Regex("\\s+")).size > 4 && !trimmed.contains("per ")) return null
            return when {
                trimmed.contains("per month") || trimmed == "monthly" || trimmed == "month" || text.contains("प्रति माह") || trimmed.contains("mahina") -> InterestRatePeriod.MONTHLY
                trimmed.contains("per year") || trimmed == "yearly" || trimmed == "annually" || trimmed == "year" || text.contains("प्रति वर्ष") || trimmed.contains("saalana") -> InterestRatePeriod.YEARLY
                trimmed.contains("per week") || trimmed == "weekly" || trimmed == "week" || text.contains("प्रति सप्ताह") -> InterestRatePeriod.WEEKLY
                trimmed.contains("per day") || trimmed == "daily" || trimmed == "day" || text.contains("प्रति दिन") -> InterestRatePeriod.DAILY
                trimmed.contains("quarterly") -> InterestRatePeriod.QUARTERLY
                trimmed.contains("half-yearly") || trimmed.contains("half yearly") -> InterestRatePeriod.HALF_YEARLY
                else -> null
            }
        }

        private fun extractRateFromText(text: String): Pair<String, InterestRatePeriod?>? {
            val m = RATE_EXTRACT_REGEX.find(text) ?: return null
            val rate = m.groupValues[1].toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString() ?: return null
            val pToken = (m.groupValues[2].ifBlank { m.groupValues[3] }).lowercase()
            val period = when {
                pToken.isBlank() -> null
                pToken.contains("day") || pToken.contains("roz") || pToken.contains("दिन") -> InterestRatePeriod.DAILY
                pToken.contains("week") || pToken.contains("haft") || pToken.contains("सप्ताह") -> InterestRatePeriod.WEEKLY
                pToken.contains("month") || pToken.contains("mahin") || pToken.contains("माह") -> InterestRatePeriod.MONTHLY
                pToken.contains("quarter") -> InterestRatePeriod.QUARTERLY
                pToken.contains("half") -> InterestRatePeriod.HALF_YEARLY
                pToken.contains("year") || pToken.contains("annu") || pToken.contains("saal") || pToken.contains("वर्ष") -> InterestRatePeriod.YEARLY
                else -> null
            }
            return rate to period
        }

        private val SPEAKER_WORDS = setOf("maine", "mene", "main", "mai", "humne", "hamne", "hum", "i", "मैंने", "मैने", "मैं", "हमने")

        /** "Maine Riya" is the speaker plus the name; only "Riya" is the borrower. */
        internal fun stripSpeakerWords(name: String): String {
            val words = name.trim().split(Regex("\\s+")).dropWhile { it.lowercase() in SPEAKER_WORDS }
            return words.joinToString(" ").ifBlank { name.trim() }
        }

        private fun extractBorrowerNameFromLoanText(text: String): String? {
            for (m in BORROWER_FROM_LOAN_TEXT.findAll(text)) {
                val raw = (1..5).firstNotNullOfOrNull { idx -> m.groupValues.getOrNull(idx)?.takeIf { it.isNotBlank() } } ?: continue
                val clean = raw.trim().split(Regex("\\s+")).takeWhile { it.lowercase() !in NON_BORROWER_WORDS }.joinToString(" ")
                val bare = stripSpeakerWords(clean)
                if (bare.length >= 2 && bare.lowercase() !in NON_BORROWER_WORDS && bare.lowercase() !in SPEAKER_WORDS) return bare
            }
            return null
        }

        private fun addDuration(base: LocalDate, amount: Long?, unitRaw: String): LocalDate? {
            val n = amount?.takeIf { it > 0 } ?: return null
            val u = unitRaw.lowercase()
            return when {
                u.startsWith("day") || u == "din" || u == "दिन" -> base.plusDays(n)
                u.startsWith("week") || u.startsWith("haft") || u == "सप्ताह" || u == "हफ्ते" || u == "हफ्ता" -> base.plusWeeks(n)
                u.startsWith("month") || u.startsWith("mahin") || u == "महीने" || u == "महीना" || u == "माह" -> base.plusMonths(n)
                u.startsWith("year") || u == "saal" || u == "साल" -> base.plusYears(n)
                else -> null
            }
        }

        private fun userTextContainsRateOrDateOnly(text: String): Boolean {
            if (text.isBlank()) return false
            if (extractExplicitRupeesPaise(text) == null) return true
            return false
        }

        private fun isEchoOfUser(candidate: String, userText: String): Boolean {
            if (userText.isBlank() || candidate.isBlank()) return false
            val normCand = candidate.lowercase().replace(Regex("[^\\p{L}\\p{N}\\s]"), " ").replace(Regex("\\s+"), " ").trim()
            val normUser = userText.lowercase().replace(Regex("[^\\p{L}\\p{N}\\s]"), " ").replace(Regex("\\s+"), " ").trim()
            return normCand == normUser || (normUser.length >= 10 && normCand.contains(normUser) && normCand.length <= normUser.length + 12)
        }

        private val CURRENCY_AMOUNT_PREFIX = Regex("""(?:₹|rs\.?|inr)\s*([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
        private val CURRENCY_AMOUNT_SUFFIX = Regex("""([\d,]+(?:\.\d{1,2})?)\s*(?:₹|rs\.?|inr|rupees?|rupaye|रुपये|रुपए|रुपया)\b""", RegexOption.IGNORE_CASE)
        private val THOUSAND_UNIT_AMOUNT = Regex("""([\d,]+(?:\.\d{1,2})?)\s*(?:k\b|hazaar\b|hajar\b|thousand\b|हज़ार|हजार)""", RegexOption.IGNORE_CASE)
        private val PERCENT_TOKEN = Regex("""[\d.]+\s*(?:%|percent|प्रतिशत)""", RegexOption.IGNORE_CASE)
        private val NUMBER_TOKEN = Regex("""\b(\d[\d,]*(?:\.\d{1,2})?)\b""")
        private val STANDALONE_NUMBER = Regex("""^\s*[\d,]+(?:\.\d{1,2})?\s*$""")
        private val WORD_AMOUNT_MAP = mapOf(
            "five hundred" to 500L, "पांच सौ" to 500L, "पाँच सौ" to 500L,
            "one thousand" to 1000L, "ek hazaar" to 1000L, "एक हज़ार" to 1000L, "एक हजार" to 1000L,
            "dedh hazaar" to 1500L, "डेढ़ हज़ार" to 1500L,
            "two thousand" to 2000L, "do hazaar" to 2000L, "दो हज़ार" to 2000L, "दो हजार" to 2000L,
            "dhai hazaar" to 2500L, "ढाई हज़ार" to 2500L,
            "three thousand" to 3000L, "teen hazaar" to 3000L, "तीन हज़ार" to 3000L, "तीन हजार" to 3000L,
            "four thousand" to 4000L, "char hazaar" to 4000L, "चार हज़ार" to 4000L, "चार हजार" to 4000L,
            "five thousand" to 5000L, "paanch hazaar" to 5000L, "panch hazaar" to 5000L, "पांच हज़ार" to 5000L, "पाँच हज़ार" to 5000L, "पांच हजार" to 5000L,
            "ten thousand" to 10000L, "das hazaar" to 10000L, "दस हज़ार" to 10000L, "दस हजार" to 10000L,
        )

        private fun looksLikeLedgerSummaryMessage(text: String): Boolean {
            if (text.isBlank()) return false
            val lower = text.lowercase()
            return LEDGER_SUMMARY_MESSAGE_CUE.any { lower.contains(it) }
        }

        private fun looksLikeHypotheticalRepayment(text: String): Boolean {
            if (text.isBlank() || looksLikeLedgerSummaryMessage(text)) return false
            val hasCondition = HYPOTHETICAL_CONDITION_CUE.containsMatchIn(text) || HYPOTHETICAL_HINDI.any { text.contains(it) }
            val hasRepay = REPAYMENT_ACTION_CUE.containsMatchIn(text) || REPAYMENT_ACTION_HINDI.any { text.contains(it) }
            if (hasCondition && hasRepay) return true
            if ((text.contains("partial payment", ignoreCase = true) || text.contains("पार्शियल पेमेंट") || text.contains("आंशिक भुगतान")) && !LEND_WORD_CUE.containsMatchIn(text)) {
                return true
            }
            return false
        }

        private fun looksLikeWhatIfAssistantMessage(text: String): Boolean {
            val lower = text.lowercase()
            return WHAT_IF_ASSISTANT_CUE.any { lower.contains(it) }
        }

        private fun looksLikeRepaymentClarificationMessage(text: String): Boolean {
            val lower = text.lowercase()
            return REPAYMENT_ASSISTANT_CUE.any { lower.contains(it) }
        }

        private fun looksLikeExplicitRepaymentStatement(text: String): Boolean {
            if (text.isBlank() || looksLikeHypotheticalRepayment(text)) return false
            if (EXPLICIT_REPAY_HINGLISH.containsMatchIn(text) || EXPLICIT_REPAY_HINDI.containsMatchIn(text)) {
                return !QUESTION_START_OR_INTERROGATIVE.containsMatchIn(text)
            }
            if (EXPLICIT_REPAY_ENGLISH.containsMatchIn(text)) {
                return !QUESTION_START_OR_INTERROGATIVE.containsMatchIn(text) && !LEND_WORD_CUE.containsMatchIn(text)
            }
            return false
        }

        private fun hasVagueMonthWithoutDay(text: String): Boolean {
            if (text.isBlank()) return false
            if (ISO_DATE_IN_TEXT.containsMatchIn(text) ||
                TODAY_CUE.containsMatchIn(text) ||
                TODAY_HINDI.any { text.contains(it) } ||
                YESTERDAY_CUE.containsMatchIn(text) ||
                YESTERDAY_HINDI.any { text.contains(it) } ||
                DAY_MONTH_WITHOUT_YEAR_IN_TEXT.containsMatchIn(text) ||
                HINDI_DAY_MONTH_WITHOUT_YEAR_IN_TEXT.containsMatchIn(text) ||
                MONTH_YEAR_IN_TEXT.find(text)?.groupValues?.getOrNull(1)?.isNotEmpty() == true ||
                HINDI_MONTH_YEAR_IN_TEXT.find(text)?.groupValues?.getOrNull(1)?.isNotEmpty() == true
            ) {
                return false
            }
            return VAGUE_MONTH_NO_DAY_CUE.containsMatchIn(text) || VAGUE_MONTH_NO_DAY_HINDI.any { text.contains(it) }
        }

        private fun parsePrincipalBasisFromText(text: String): InterestPrincipalBasis? {
            if (text.isBlank()) return null
            if (FULL_BASIS_CUE.containsMatchIn(text) || FULL_BASIS_HINDI.any { text.contains(it) }) {
                return InterestPrincipalBasis.FULL_PRINCIPAL
            }
            if (REMAINING_BASIS_CUE.containsMatchIn(text) || REMAINING_BASIS_HINDI.any { text.contains(it) }) {
                return InterestPrincipalBasis.REMAINING_PRINCIPAL
            }
            return null
        }

        private fun isContinuingRepaymentConversation(userText: String, recentTurns: List<String>): Boolean {
            if (userText.isBlank() || recentTurns.isEmpty()) return false
            if (hasAllLoansCue(userText) ||
                looksLikeInterestQuery(userText) ||
                looksLikeLoanDetailsQuery(userText) ||
                looksLikeRepaymentHistoryQuery(userText) ||
                looksLikeBalanceQuery(userText)
            ) return false
            val prev = recentTurns.firstOrNull { it.isNotBlank() } ?: return false
            if (!looksLikeRepaymentClarificationMessage(prev)) return false
            return userTextContainsDateHint(userText) ||
                hasNumericCueForAmount(userText) ||
                parsePrincipalBasisFromText(userText) != null ||
                userText.trim().split(Regex("\\s+")).size <= 5
        }

        private fun isContinuingWhatIfConversation(userText: String, recentTurns: List<String>): Boolean {
            if (userText.isBlank() || recentTurns.isEmpty()) return false
            val prev = recentTurns.firstOrNull { it.isNotBlank() } ?: return false
            if (looksLikeLedgerSummaryMessage(prev)) return false
            val prevIsWhatIf = looksLikeWhatIfAssistantMessage(prev) || looksLikeHypotheticalRepayment(prev)
            if (!prevIsWhatIf) return false
            if (parsePrincipalBasisFromText(userText) != null) return true
            if (hasAllLoansCue(userText) ||
                looksLikePortfolioQuery(userText) ||
                looksLikeInterestQuery(userText) ||
                looksLikeLoanDetailsQuery(userText) ||
                looksLikeRepaymentHistoryQuery(userText) ||
                looksLikeNonInterestSwitch(userText) ||
                looksLikeBalanceQuery(userText)
            ) return false
            val words = userText.trim().split(Regex("\\s+"))
            return userTextContainsDateHint(userText) ||
                hasNumericCueForAmount(userText) ||
                FOLLOW_UP_PREFIX_CUE.containsMatchIn(userText.trim()) ||
                words.size <= 6
        }

        private fun userTextContainsDateHint(text: String): Boolean =
            text.isNotBlank() && (
                DATE_HINT_CUE.containsMatchIn(text) ||
                    DATE_HINT_HINDI.any { text.contains(it) } ||
                    TODAY_CUE.containsMatchIn(text) ||
                    TOMORROW_CUE.containsMatchIn(text) ||
                    ISO_DATE_IN_TEXT.containsMatchIn(text)
                )

        private fun hasNumericCueForAmount(text: String): Boolean =
            extractExplicitRupeesPaise(text) != null

        internal fun extractExplicitRupeesPaise(text: String): Long? {
            if (text.isBlank()) return null
            CURRENCY_AMOUNT_PREFIX.find(text)?.groupValues?.getOrNull(1)?.let { raw ->
                toPaise(raw)?.let { return it }
            }
            CURRENCY_AMOUNT_SUFFIX.find(text)?.groupValues?.getOrNull(1)?.let { raw ->
                toPaise(raw)?.let { return it }
            }
            THOUSAND_UNIT_AMOUNT.find(text)?.groupValues?.getOrNull(1)?.let { raw ->
                val bd = raw.replace(",", "").toBigDecimalOrNull() ?: return@let
                val paise = runCatching { bd.multiply(BigDecimal(100_000)).toLong() }.getOrNull()
                if (paise != null && paise > 0) return paise
            }
            val lower = text.lowercase()
            WORD_AMOUNT_MAP.entries.firstOrNull { lower.contains(it.key) }?.value?.let { rupees ->
                return rupees * 100L
            }
            val stripped = text
                .replace(ISO_DATE_IN_TEXT, " ")
                .replace(MONTH_YEAR_IN_TEXT, " ")
                .replace(HINDI_MONTH_YEAR_IN_TEXT, " ")
                .replace(DAY_MONTH_WITHOUT_YEAR_IN_TEXT, " ")
                .replace(HINDI_DAY_MONTH_WITHOUT_YEAR_IN_TEXT, " ")
                .replace(MONTH_WITHOUT_YEAR_IN_TEXT, " ")
                .replace(RELATIVE_DURATION_IN_TEXT, " ")
                .replace(DURATION_LATER_IN_TEXT, " ")
                .replace(HINDI_RELATIVE_DURATION_IN_TEXT, " ")
                .replace(ANY_DURATION_TOKEN, " ")
                .replace(PERCENT_TOKEN, " ")
            if (STANDALONE_NUMBER.matches(stripped)) {
                return toPaise(stripped.trim())
            }
            val candidate = NUMBER_TOKEN.findAll(stripped).mapNotNull { m ->
                val raw = m.groupValues[1].replace(",", "")
                val bd = raw.toBigDecimalOrNull() ?: return@mapNotNull null
                val longVal = bd.toLong()
                // Avoid confusing bare years/day numbers with money when they weren't currency-tagged.
                if (longVal in 2020L..2040L && text.contains(MONTH_WITHOUT_YEAR_IN_TEXT)) return@mapNotNull null
                if (longVal < 1L) return@mapNotNull null
                runCatching { bd.multiply(BigDecimal(100)).toLong() }.getOrNull()
            }.firstOrNull()
            return candidate?.takeIf { it > 0 }
        }

        private fun toPaise(rawNumber: String): Long? {
            val bd = rawNumber.replace(",", "").toBigDecimalOrNull() ?: return null
            val paise = runCatching { bd.multiply(BigDecimal(100)).toLong() }.getOrNull() ?: return null
            return paise.takeIf { it > 0 }
        }

        private fun parseMonthName(token: String): Int? = when (token.lowercase().take(3)) {
            "jan" -> 1; "feb" -> 2; "mar" -> 3; "apr" -> 4; "may" -> 5; "jun" -> 6
            "jul" -> 7; "aug" -> 8; "sep" -> 9; "oct" -> 10; "nov" -> 11; "dec" -> 12
            else -> null
        }

        private fun parseHindiMonthName(token: String): Int? = when (token) {
            "जनवरी" -> 1
            "फ़रवरी", "फरवरी" -> 2
            "मार्च" -> 3
            "अप्रैल" -> 4
            "मई" -> 5
            "जून" -> 6
            "जुलाई" -> 7
            "अगस्त" -> 8
            "सितंबर" -> 9
            "अक्टूबर" -> 10
            "नवंबर" -> 11
            "दिसंबर" -> 12
            else -> null
        }

        private val RATE_DAY = Regex("""\b(per\s*day|a\s*day|each\s*day|every\s*day|daily|per\s*din|har\s*din|din\s*(ka|ki|me|mein)|roz|rozana|rojana|prati\s*din)\b""", RegexOption.IGNORE_CASE)
        private val RATE_WEEK = Regex("""\b(per\s*week|a\s*week|each\s*week|every\s*week|weekly|har\s*(hafte|hafta|saptah)|(hafte|hafta)\s*(ka|ki)|prati\s*saptah)\b""", RegexOption.IGNORE_CASE)
        private val RATE_WEEK_HINDI = listOf("प्रति सप्ताह", "हर हफ्ते", "हर सप्ताह", "साप्ताहिक", "हफ्ते का", "हफ्ते की", "सप्ताह का")
        private val RATE_MONTH = Regex("""\b(per\s*month|a\s*month|each\s*month|every\s*month|monthly|har\s*(mahine|mahina|maheene|mahin)|(mahine|mahina|maheene)\s*(ka|ki)|prati\s*maah?)\b""", RegexOption.IGNORE_CASE)
        private val RATE_YEAR = Regex("""\b(per\s*year|a\s*year|each\s*year|every\s*year|yearly|annual|annually|per\s*annum|har\s*(saal|sal|varsh)|(saal|sal)\s*(ka|ki)|saalana|salana)\b""", RegexOption.IGNORE_CASE)
        private val RATE_DAY_HINDI = listOf("प्रति दिन", "प्रतिदिन", "हर दिन", "रोज़", "रोजाना", "रोज", "दैनिक", "दिन का", "दिन की")
        private val RATE_MONTH_HINDI = listOf("प्रति माह", "हर महीने", "हर माह", "मासिक", "महीने का", "महीने की")
        private val RATE_YEAR_HINDI = listOf("प्रति वर्ष", "हर साल", "सालाना", "वार्षिक", "साल का", "साल की")
        private val RATE_WORD = Regex("""(\b(rate|percent|percentage|dar)\b|%)""", RegexOption.IGNORE_CASE)
        private val RATE_WORD_HINDI = listOf("दर", "प्रतिशत")
        private val EARNING_CUE = Regex("""\b(getting|earn|earning|earned|earnings|income|kamai|kama\w*|milega|milta|milti|mil\s*raha|mil\s*rahi|receive|receiving|make|making)\b""", RegexOption.IGNORE_CASE)
        private val EARNING_HINDI = listOf("कमा", "कमाई", "आमदनी", "मिल रहा", "मिल रही", "मिलेगा", "मिलता")

        /** Picks the unit mentioned first, so "per day ... per year" answers the first. */
        private fun rateUnitIn(text: String): InterestUnit? {
            if (text.isBlank()) return null
            val hits = buildList {
                RATE_DAY.find(text)?.let { add(it.range.first to InterestUnit.DAY) }
                RATE_WEEK.find(text)?.let { add(it.range.first to InterestUnit.WEEK) }
                RATE_MONTH.find(text)?.let { add(it.range.first to InterestUnit.MONTH) }
                RATE_YEAR.find(text)?.let { add(it.range.first to InterestUnit.YEAR) }
                RATE_DAY_HINDI.mapNotNull { w -> text.indexOf(w).takeIf { it >= 0 } }.minOrNull()?.let { add(it to InterestUnit.DAY) }
                RATE_WEEK_HINDI.mapNotNull { w -> text.indexOf(w).takeIf { it >= 0 } }.minOrNull()?.let { add(it to InterestUnit.WEEK) }
                RATE_MONTH_HINDI.mapNotNull { w -> text.indexOf(w).takeIf { it >= 0 } }.minOrNull()?.let { add(it to InterestUnit.MONTH) }
                RATE_YEAR_HINDI.mapNotNull { w -> text.indexOf(w).takeIf { it >= 0 } }.minOrNull()?.let { add(it to InterestUnit.YEAR) }
            }
            return hits.minByOrNull { it.first }?.second
        }

        private fun looksLikeEarningQuery(text: String): Boolean =
            text.isNotBlank() && (EARNING_CUE.containsMatchIn(text) || EARNING_HINDI.any { text.contains(it) })

        private fun hasNewLoanCue(text: String): Boolean =
            text.isNotBlank() && (NEW_LOAN_CUE.containsMatchIn(text) || NEW_LOAN_HINDI.any { text.contains(it) })

        private fun looksLikeEditRequest(text: String): Boolean =
            text.isNotBlank() && !hasNewLoanCue(text) && (EDIT_CUE.containsMatchIn(text) || EDIT_HINDI.any { text.contains(it) })

        private fun hasAllLoansCue(text: String): Boolean =
            text.isNotBlank() && (ALL_LOANS_CUE.containsMatchIn(text) || ALL_LOANS_HINDI.any { text.contains(it) })

        private fun looksLikePortfolioQuery(text: String): Boolean =
            PORTFOLIO_QUERY_CUE.containsMatchIn(text) || PORTFOLIO_QUERY_HINDI.any { text.contains(it) }

        private fun looksLikeLoanDetailsQuery(text: String): Boolean =
            text.isNotBlank() && (
                LOAN_DETAILS_CUE.containsMatchIn(text) ||
                    LOAN_DETAILS_HINDI.any { text.contains(it) } ||
                    (text.contains("कब") && listOf("लोन", "उधार", "दिया", "लिया", "लिए").any { text.contains(it) })
                )

        private fun looksLikeRepaymentHistoryQuery(text: String): Boolean =
            text.isNotBlank() && (REPAYMENT_HISTORY_CUE.containsMatchIn(text) || REPAYMENT_HISTORY_HINDI.any { text.contains(it) })

        private fun looksLikeBalanceQuery(text: String): Boolean =
            text.isNotBlank() && (BALANCE_QUERY_CUE.containsMatchIn(text) || BALANCE_QUERY_HINDI.any { text.contains(it) })

        private fun looksLikeExplicitMonthSummary(text: String): Boolean =
            text.isNotBlank() && (MONTHLY_SUMMARY_EXPLICIT_CUE.containsMatchIn(text) || MONTHLY_SUMMARY_HINDI.any { text.contains(it) })

        private fun looksLikeInterestQuery(text: String): Boolean =
            text.isNotBlank() && (INTEREST_QUERY_CUE.containsMatchIn(text) || INTEREST_QUERY_HINDI.any { text.contains(it) })

        private fun looksLikeNonInterestSwitch(text: String): Boolean =
            NON_INTEREST_SWITCH_CUE.containsMatchIn(text)

        private fun looksLikeFollowUpQuery(userText: String, priorUserText: String): Boolean {
            if (priorUserText.isBlank() || userText.isBlank()) return false
            val words = userText.trim().split(Regex("\\s+"))
            if (hasNewLoanCue(userText) || looksLikeEditRequest(userText)) return false
            if (FOLLOW_UP_PREFIX_CUE.containsMatchIn(userText.trim())) return true
            return words.size <= 6 && (
                MONTH_WITHOUT_YEAR_IN_TEXT.containsMatchIn(userText) ||
                    PERSON_PRONOUN.containsMatchIn(userText) ||
                    PERSON_PRONOUN_HINDI.any { userText.contains(it) } ||
                    userText.trim().endsWith("then", ignoreCase = true)
                )
        }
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
            loanType = currentLoanType,
            maturityDate = newMaturityDate ?: currentMaturityDate,
            date = rateEffectiveDate,
        ),
        resolvedBorrowerId = borrowerId,
        resolvedLoanId = loanId,
    )
    is RecordRepaymentAction -> Interpretation(IntentType.RECORD_REPAYMENT, Entities(borrowerName = borrowerName, amountPaise = amountPaise, date = date, interestBasis = principalBasis), resolvedLoanId = loanId)
}

