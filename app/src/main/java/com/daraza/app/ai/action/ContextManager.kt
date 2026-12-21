package com.daraza.app.ai.action

import com.daraza.app.ai.AiStrings
import com.daraza.app.ai.intent.EntityExtractor
import com.daraza.app.ai.intent.GrammaticalRoleAnalyzer
import com.daraza.app.ai.intent.IntentType
import com.daraza.app.ai.intent.Interpretation
import com.daraza.app.ai.query.InterestUnit
import com.daraza.app.ai.query.rateLabel
import com.daraza.app.domain.error.getOrNull
import com.daraza.app.domain.finance.LoanBalanceCalculator
import com.daraza.app.domain.finance.LoanSnapshot
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.InterestPrincipalBasis
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.Loan
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.util.DateFormatter
import com.daraza.app.util.formatInr
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth

/**
 * Explicit multi-turn conversational state computed for a single validation pass.
 * Keeps active/prior utterance selection and follow-up flags inspectable and unit-testable.
 */
data class ConversationContext(
    val activeUserText: String,
    val activePriorUserText: String,
    val recentTurns: List<String>,
    val topicPriorUserText: String,
    val effectiveRatePrior: String,
    val followUp: Boolean,
    val carriedInterest: Boolean,
)

/**
 * Outcome of inspecting an unconfirmed [ProposedAction] against a new user turn.
 * Mutations remain routed back through [IntentValidator] so confirmation cards and ledger rules stay single-sourced.
 */
sealed interface PendingTurnOutcome {
    data class Resolved(val understanding: Understanding) : PendingTurnOutcome
    data class DispatchCreateLoan(val interpretation: Interpretation) : PendingTurnOutcome
    data class DispatchRecordRepayment(val interpretation: Interpretation) : PendingTurnOutcome
    data class DispatchEditLoan(val interpretation: Interpretation) : PendingTurnOutcome
}

/**
 * Owns multi-turn conversation carryover, invented-name scrubbing, topic tracking,
 * and pending-proposal follow-up interpretation while preserving ledger history locks.
 */
class ContextManager(
    private val ledger: LedgerGateway,
    private val resolver: EntityResolver,
) {
    /** Builds the explicit multi-turn [ConversationContext] after sanitizing hallucinated borrower names. */
    suspend fun buildContext(
        interpretation: Interpretation,
        userText: String,
        priorUserText: String,
        priorConversation: List<String>,
        fromChoice: Boolean,
    ): Pair<Interpretation, ConversationContext> {
        val cleaned = if (fromChoice) {
            interpretation
        } else {
            dropInventedName(interpretation, userText, priorConversation.ifEmpty { listOf(priorUserText) })
        }
        val activeUserText = if (fromChoice) "" else userText
        val activePriorUserText = if (fromChoice) "" else priorUserText
        val recentTurns = if (fromChoice) emptyList() else priorConversation.ifEmpty { listOfNotNull(priorUserText.takeIf { it.isNotBlank() }) }
        val topicPrior = if (fromChoice) "" else resolveTopicPriorUserText(activePriorUserText, recentTurns)
        val effectiveRatePrior = topicPrior.ifBlank { activePriorUserText }
        val followUp = !fromChoice && (
            looksLikeFollowUpQuery(activeUserText, activePriorUserText) ||
                resolver.looksLikeSingleBorrowerCorrection(
                    cleaned,
                    activeUserText,
                    activePriorUserText,
                    blockedByNewOrEdit = GrammaticalRoleAnalyzer.hasNewLoanCue(activeUserText) || GrammaticalRoleAnalyzer.looksLikeEditRequest(activeUserText),
                )
            )
        val carriedInterest = followUp &&
            GrammaticalRoleAnalyzer.looksLikeInterestQuery(topicPrior) &&
            !GrammaticalRoleAnalyzer.looksLikeNonInterestSwitch(activeUserText)
        return cleaned to ConversationContext(
            activeUserText = activeUserText,
            activePriorUserText = activePriorUserText,
            recentTurns = recentTurns,
            topicPriorUserText = topicPrior,
            effectiveRatePrior = effectiveRatePrior,
            followUp = followUp,
            carriedInterest = carriedInterest,
        )
    }

    /**
     * Removes a borrower name the model made up. Kept ONLY when the user named them (including cross-script variants of an
     * active borrower mentioned in [userText]), OR when this turn is a genuine follow-up/continuation to [conversation]
     * that does not introduce a different person. Never rescues stale names into standalone messages.
     */
    suspend fun dropInventedName(i: Interpretation, userText: String, conversation: List<String>): Interpretation {
        val name = i.entities.borrowerName?.trim()?.takeIf { it.isNotEmpty() } ?: return i
        if (i.resolvedBorrowerId != null || userText.isBlank()) return i
        if (EntityResolver.nameAppearsIn(userText, name)) return i
        val borrowers = resolver.activeBorrowers(includeArchived = false)
        val inLedgerForUserText = borrowers.any { b ->
            NameMatcher.mentionsBorrower(userText, b.borrower.name) &&
                (NameMatcher.normalize(b.borrower.name) == NameMatcher.normalize(name) || NameMatcher.mentionsBorrower(name, b.borrower.name))
        }
        if (inLedgerForUserText) return i
        if (GrammaticalRoleAnalyzer.looksLikePortfolioQuery(userText) || GrammaticalRoleAnalyzer.hasAllLoansCue(userText)) {
            return i.copy(entities = i.entities.copy(borrowerName = null))
        }
        if (hasExplicitOtherPersonInText(i.intent, userText)) {
            return i.copy(entities = i.entities.copy(borrowerName = null))
        }
        val hasPriorTurns = conversation.any { it.isNotBlank() }
        if (!hasPriorTurns) {
            val inLedger = borrowers.any { b ->
                NameMatcher.normalize(b.borrower.name) == NameMatcher.normalize(name) || NameMatcher.mentionsBorrower(name, b.borrower.name)
            }
            return if (inLedger) i else i.copy(entities = i.entities.copy(borrowerName = null))
        }
        if (shouldCarryBorrowerFromConversation(i, userText, conversation) &&
            conversation.any { it.isNotBlank() && EntityResolver.nameAppearsIn(it, name) }
        ) {
            return i
        }
        return i.copy(entities = i.entities.copy(borrowerName = null))
    }

    private suspend fun hasExplicitOtherPersonInText(intent: IntentType, userText: String): Boolean {
        val explicitExisting = resolver.recoverExplicitBorrower(
            Interpretation(intent),
            userText,
            hasAllLoans = GrammaticalRoleAnalyzer.hasAllLoansCue(userText),
        )
        if (explicitExisting.resolvedBorrowerId != null || explicitExisting.entities.borrowerName != null) return true
        return EntityExtractor.extractBorrowerNameFromLoanText(userText) != null ||
            EntityExtractor.extractSubjectNameFromStatement(userText) != null
    }

    /** True when the current message is a follow-up/pronoun/clarification reply that should inherit a borrower from [conversation]. */
    suspend fun shouldCarryBorrowerFromConversation(
        i: Interpretation,
        userText: String,
        conversation: List<String>,
    ): Boolean {
        if (conversation.none { it.isNotBlank() }) return false
        if (GrammaticalRoleAnalyzer.looksLikePortfolioQuery(userText) || GrammaticalRoleAnalyzer.hasAllLoansCue(userText)) return false
        if (hasExplicitOtherPersonInText(i.intent, userText)) return false
        val trimmed = userText.trim()
        val words = trimmed.split(Regex("\\s+"))
        if (GrammaticalRoleAnalyzer.FOLLOW_UP_PREFIX_CUE.containsMatchIn(trimmed)) return true
        if (GrammaticalRoleAnalyzer.PERSON_PRONOUN.containsMatchIn(userText) || GrammaticalRoleAnalyzer.PERSON_PRONOUN_HINDI.any { userText.contains(it) }) return true
        if (GrammaticalRoleAnalyzer.looksLikeHypotheticalRepayment(userText)) return true
        if (words.size <= 6) return true
        val prev = conversation.firstOrNull { it.isNotBlank() } ?: return false
        val activeClarification = looksLikeCreateLoanClarificationMessage(prev) ||
            looksLikeRepaymentClarificationMessage(prev) ||
            looksLikeWhatIfAssistantMessage(prev)
        return activeClarification &&
            !GrammaticalRoleAnalyzer.looksLikeCreateLoanStatement(userText) &&
            !GrammaticalRoleAnalyzer.looksLikeExplicitRepaymentStatement(userText)
    }

    /** Finds the relevant preceding query topic in [recentTurns], skipping intermediate clarification or mutation chatter. */
    fun resolveTopicPriorUserText(activePriorUserText: String, recentTurns: List<String>): String {
        if (activePriorUserText.isNotBlank() && isQueryTopicTurn(activePriorUserText)) {
            return activePriorUserText
        }
        val fallbackTurn = recentTurns.firstOrNull { turn ->
            !looksLikeCreateLoanClarificationMessage(turn) &&
                !looksLikeWhatIfAssistantMessage(turn) &&
                !looksLikeRepaymentClarificationMessage(turn) &&
                !GrammaticalRoleAnalyzer.looksLikeCreateLoanStatement(turn) &&
                !GrammaticalRoleAnalyzer.looksLikeExplicitRepaymentStatement(turn) &&
                !GrammaticalRoleAnalyzer.looksLikeHypotheticalRepayment(turn) &&
                isQueryTopicTurn(turn)
        }.orEmpty()
        return listOf(activePriorUserText, fallbackTurn).filter { it.isNotBlank() }.joinToString(" ")
    }

    private fun isQueryTopicTurn(turn: String): Boolean =
        GrammaticalRoleAnalyzer.looksLikeInterestQuery(turn) ||
            EntityExtractor.looksLikeEarningQuery(turn) ||
            GrammaticalRoleAnalyzer.looksLikeBalanceQuery(turn) ||
            GrammaticalRoleAnalyzer.looksLikeLoanDetailsQuery(turn) ||
            GrammaticalRoleAnalyzer.looksLikeRepaymentHistoryQuery(turn) ||
            EntityExtractor.resolveTextDate(turn, ledger.today) != null

    /** Carries a per-day/month/year rate-unit question across short follow-ups ("what about Rahul?"). */
    fun carriedRateUnit(text: String, priorText: String): InterestUnit? {
        if (text.isBlank() || priorText.isBlank()) return null
        if (GrammaticalRoleAnalyzer.looksLikeHypotheticalRepayment(text) ||
            GrammaticalRoleAnalyzer.looksLikeExplicitRepaymentStatement(text) ||
            GrammaticalRoleAnalyzer.hasNewLoanCue(text)
        ) return null
        if (GrammaticalRoleAnalyzer.looksLikeNonInterestSwitch(text) ||
            GrammaticalRoleAnalyzer.looksLikeBalanceQuery(text) ||
            GrammaticalRoleAnalyzer.looksLikeLoanDetailsQuery(text) ||
            GrammaticalRoleAnalyzer.looksLikeRepaymentHistoryQuery(text)
        ) return null
        val priorUnit = EntityExtractor.rateUnitIn(priorText) ?: return null
        if (!(GrammaticalRoleAnalyzer.looksLikeInterestQuery(priorText) || EntityExtractor.looksLikeEarningQuery(priorText))) return null
        val words = text.trim().split(Regex("\\s+")).size
        return priorUnit.takeIf {
            words <= 6 && (GrammaticalRoleAnalyzer.FOLLOW_UP_PREFIX_CUE.containsMatchIn(text.trim()) || GrammaticalRoleAnalyzer.hasAllLoansCue(text))
        }
    }

    /** Clears an inferred borrower name when the user asked an overall/all-loans question without naming anyone or using a pronoun. */
    fun stripPortfolioCarryover(i: Interpretation, userText: String): Interpretation {
        val name = i.entities.borrowerName
        if ((i.resolvedBorrowerId == null && name.isNullOrBlank()) || userText.isBlank()) return i
        if (!GrammaticalRoleAnalyzer.looksLikePortfolioQuery(userText) && !GrammaticalRoleAnalyzer.hasAllLoansCue(userText)) return i
        if (name != null && NameMatcher.mentionsBorrower(userText, name)) return i
        if (GrammaticalRoleAnalyzer.PERSON_PRONOUN.containsMatchIn(userText) || GrammaticalRoleAnalyzer.PERSON_PRONOUN_HINDI.any { userText.contains(it) }) return i
        return i.copy(entities = i.entities.copy(borrowerName = null), resolvedBorrowerId = null)
    }

    /** True when a short follow-up refers back to [priorUserText] (pronouns, prefix cues, month-without-year, "all"). */
    fun looksLikeFollowUpQuery(userText: String, priorUserText: String): Boolean {
        if (priorUserText.isBlank() || userText.isBlank()) return false
        val words = userText.trim().split(Regex("\\s+"))
        if (GrammaticalRoleAnalyzer.hasNewLoanCue(userText) || GrammaticalRoleAnalyzer.looksLikeEditRequest(userText)) return false
        if (GrammaticalRoleAnalyzer.FOLLOW_UP_PREFIX_CUE.containsMatchIn(userText.trim())) return true
        if (words.size <= 6 && GrammaticalRoleAnalyzer.hasAllLoansCue(userText) && !GrammaticalRoleAnalyzer.looksLikeExplicitMonthSummary(userText) &&
            !userText.contains("total lent", ignoreCase = true) && !userText.contains("overdue", ignoreCase = true)
        ) return true
        return words.size <= 6 && (
            EntityExtractor.containsMonthWithoutYear(userText) ||
                GrammaticalRoleAnalyzer.PERSON_PRONOUN.containsMatchIn(userText) ||
                GrammaticalRoleAnalyzer.PERSON_PRONOUN_HINDI.any { userText.contains(it) } ||
                userText.trim().endsWith("then", ignoreCase = true)
            )
    }

    /** Resolves borrower identity for repayment/simulation turns from current text, stale-entity scrub, or recent turns. */
    suspend fun resolveContextualBorrower(i: Interpretation, userText: String, recentTurns: List<String>): Interpretation {
        if (GrammaticalRoleAnalyzer.hasAllLoansCue(userText) || GrammaticalRoleAnalyzer.looksLikePortfolioQuery(userText)) {
            return i.copy(entities = i.entities.copy(borrowerName = null), resolvedBorrowerId = null)
        }
        val explicitCurrent = resolver.recoverExplicitBorrower(
            i.copy(entities = i.entities.copy(borrowerName = null), resolvedBorrowerId = null),
            userText,
            hasAllLoans = GrammaticalRoleAnalyzer.hasAllLoansCue(userText),
        )
        if (explicitCurrent.resolvedBorrowerId != null || explicitCurrent.entities.borrowerName != null) {
            return explicitCurrent.copy(entities = i.entities.copy(borrowerName = explicitCurrent.entities.borrowerName ?: i.entities.borrowerName))
        }
        val cleared = resolver.overrideStaleUnmatchedBorrower(i, userText)
        if (cleared.resolvedBorrowerId != null) return cleared
        val eName = cleared.entities.borrowerName?.trim().takeIf { !it.isNullOrEmpty() }
        if (eName != null && (userText.isBlank() || NameMatcher.mentionsBorrower(userText, eName))) {
            // Preserve the user's Devanagari spelling (e.g. "इंडिया" instead of LLM-transliterated "India").
            if (userText.isNotBlank() &&
                !userText.contains(eName, ignoreCase = true) &&
                eName.any { it in 'a'..'z' || it in 'A'..'Z' } &&
                NameMatcher.hasDevanagari(userText)
            ) {
                val eKey = NameMatcher.phoneticKey(eName)
                val devSurface = userText.trim().split(Regex("\\s+")).firstOrNull { tok ->
                    NameMatcher.hasDevanagari(tok) && NameMatcher.phoneticKey(tok) == eKey
                }
                if (devSurface != null) {
                    return cleared.copy(entities = cleared.entities.copy(borrowerName = devSurface))
                }
            }
            return cleared
        }
        for (turn in recentTurns) {
            if (turn.isBlank()) continue
            val recovered = resolver.recoverExplicitBorrower(
                Interpretation(i.intent),
                turn,
                hasAllLoans = GrammaticalRoleAnalyzer.hasAllLoansCue(turn),
            )
            if (recovered.resolvedBorrowerId != null || recovered.entities.borrowerName != null) {
                return cleared.copy(
                    entities = cleared.entities.copy(borrowerName = recovered.entities.borrowerName ?: eName),
                    resolvedBorrowerId = recovered.resolvedBorrowerId,
                )
            }
        }
        return cleared
    }

    /** Carries forward an explicit payment amount only along active contiguous repayment or what-if clarification threads. */
    fun resolveContextualAmountPaise(
        i: Interpretation,
        userText: String,
        recentTurns: List<String>,
        forWhatIf: Boolean,
    ): Long? {
        if (userText.isBlank()) return i.entities.amountPaise ?: i.entities.principalPaise
        EntityExtractor.extractExplicitRupeesPaise(userText)?.let { return it }
        // "पूरा पैसे" / "full money" means the loan's full balance, never a stale amount from an earlier chat turn,
        // unless the user is directly replying to a remaining-vs-full interest basis prompt.
        if (EntityExtractor.mentionsFullPayoff(userText) && !isAnsweringPrincipalBasisQuestion(userText, recentTurns)) return null
        val modelAmt = i.entities.amountPaise ?: i.entities.principalPaise
        if (modelAmt != null && modelAmt > 0 && (EntityExtractor.hasNumericCueForAmount(userText) || i.resolvedLoanId != null)) {
            return modelAmt
        }
        for (turn in recentTurns) {
            val isSameThreadTurn = if (forWhatIf) {
                looksLikeWhatIfAssistantMessage(turn) || GrammaticalRoleAnalyzer.looksLikeHypotheticalRepayment(turn)
            } else {
                looksLikeRepaymentClarificationMessage(turn) || GrammaticalRoleAnalyzer.looksLikeExplicitRepaymentStatement(turn)
            }
            if (!isSameThreadTurn) break
            EntityExtractor.extractExplicitRupeesPaise(turn)?.let { return it }
        }
        return null
    }

    /** Recovers a payment date embedded in the assistant's repayment clarification prompt when the user selects basis or a short reply. */
    fun inheritDateFromRepaymentPrompt(userText: String, recentTurns: List<String>): LocalDate? {
        val basisPicked = resolvePrincipalBasis(userText, recentTurns) != null ||
            userText.trim().split(Regex("\\s+")).size <= 4
        if (!basisPicked) return null
        for (turn in recentTurns) {
            if (!looksLikeRepaymentClarificationMessage(turn)) break
            EntityExtractor.extractExactDateFromPrompt(turn)?.let { return it }
        }
        return null
    }

    /** Resolves (repaymentDate, optional projectionDate) for what-if simulations without letting small models invent `today`. */
    fun resolveWhatIfDates(i: Interpretation, userText: String, recentTurns: List<String>): Pair<LocalDate?, LocalDate?> {
        val carriedProj = i.entities.projectionDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?: run {
                var found: LocalDate? = null
                for (turn in recentTurns) {
                    if (!looksLikeWhatIfAssistantMessage(turn) && !GrammaticalRoleAnalyzer.looksLikeHypotheticalRepayment(turn)) break
                    val p = EntityExtractor.extractProjectionDateFromPrompt(turn)
                    if (p != null) {
                        found = p
                        break
                    }
                }
                found
            }
        if (i.intent == IntentType.SIMULATE_REPAYMENT && i.resolvedLoanId != null && i.entities.date != null) {
            runCatching { LocalDate.parse(i.entities.date) }.getOrNull()?.let { ret ->
                return ret to carriedProj?.takeIf { it.isAfter(ret) }
            }
        }
        val priorText = recentTurns.firstOrNull().orEmpty()
        val (textPay, textProj) = EntityExtractor.resolveWhatIfTwoDatesFromText(userText, ledger.today, priorText)
        if (textPay != null) {
            return textPay to (textProj ?: carriedProj)?.takeIf { it.isAfter(textPay) }
        }
        if (textProj != null) {
            return null to textProj
        }
        val modelDate = i.entities.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?: i.entities.month?.let { runCatching { YearMonth.parse(it).atEndOfMonth() }.getOrNull() }
        if (modelDate != null && modelDate != ledger.today && EntityExtractor.userTextContainsDateHint(userText)) {
            return modelDate to carriedProj?.takeIf { it.isAfter(modelDate) }
        }
        if (resolvePrincipalBasis(userText, recentTurns) != null) {
            for (turn in recentTurns) {
                if (!looksLikeWhatIfAssistantMessage(turn) && !GrammaticalRoleAnalyzer.looksLikeHypotheticalRepayment(turn)) break
                EntityExtractor.extractExactDateFromPrompt(turn)?.let { ret ->
                    return ret to carriedProj?.takeIf { it.isAfter(ret) }
                }
            }
        }
        return null to carriedProj
    }

    /** Resolves a return/projection date for what-if simulations without letting small models invent `today`. */
    fun resolveWhatIfReturnDate(i: Interpretation, userText: String, recentTurns: List<String>): LocalDate? =
        resolveWhatIfDates(i, userText, recentTurns).first

    fun extractExplicitDateInReply(userText: String, recentTurns: List<String>): LocalDate? {
        if (userText.isBlank()) return null
        return EntityExtractor.resolveExplicitPastOrTodayDateFromText(userText, ledger.today, recentTurns.firstOrNull().orEmpty())
    }

    /**
     * Merges user-spoken figures, rates, dates, and ongoing clarification-thread terms into a [IntentType.CREATE_LOAN]
     * interpretation while guarding against hallucinated fixed-term dates or copied unrelated borrower names.
     */
    suspend fun mergeCreateLoanContext(
        i: Interpretation,
        userText: String,
        recentTurns: List<String>,
    ): Interpretation {
        val e = i.entities
        var borrowerName = e.borrowerName?.let { EntityExtractor.stripSpeakerWords(it) }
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
        val userTurns = recentTurns.filterNot(::looksLikeCreateLoanClarificationMessage)
        val answeringRatePrompt = userText.isNotBlank() &&
            !GrammaticalRoleAnalyzer.looksLikeCreateLoanStatement(userText) &&
            recentTurns.firstOrNull { it.isNotBlank() }?.let(::isAskingInterestRateQuestion) == true
        val bareRateReply = if (answeringRatePrompt) EntityExtractor.extractBareRateReply(userText) else null
        if (answeringRatePrompt && !EntityExtractor.hasCurrencyCue(userText)) {
            // Replying "6" to "What interest rate should I use?" is a percentage rate, NEVER ₹6.00 principal.
            principalPaise = null
        }
        val hasExplicitDateOrDur = userText.isNotBlank() && (
            EntityExtractor.hasExplicitDateOrDurationCue(userText) ||
                userTurns.any { EntityExtractor.hasExplicitDateOrDurationCue(it) }
            )
        if (userText.isNotBlank() && !hasExplicitDateOrDur) {
            maturityDate = null
            // Prevent small local models from inventing FIXED_TERM when neither user text nor prior turns mentioned a due date or "fixed".
            if (loanType == LoanType.FIXED_TERM &&
                EntityExtractor.parseLoanTypeFromText(userText) != LoanType.FIXED_TERM &&
                userTurns.none { EntityExtractor.parseLoanTypeFromText(it) == LoanType.FIXED_TERM }
            ) {
                loanType = null
            }
        }

        if (userText.isNotBlank() && GrammaticalRoleAnalyzer.looksLikeCreateLoanStatement(userText)) {
            if (!EntityExtractor.userTextContainsRateOrDateOnly(userText)) {
                EntityExtractor.extractExplicitRupeesPaise(userText)?.let { principalPaise = it }
            }
            EntityExtractor.extractRateFromText(userText)?.let { (r, p) ->
                rate = r
                if (p != null) ratePeriod = p
            }
        }
        if (userText.isNotBlank()) {
            val textLoanType = EntityExtractor.parseLoanTypeFromText(userText)
            val textDue = EntityExtractor.extractLoanDueDateFromText(userText, baseDate, ledger.today)
            if (textLoanType == LoanType.OPEN_ENDED && textDue == null) {
                loanType = LoanType.OPEN_ENDED
                maturityDate = null
            } else if (loanType == null) {
                loanType = textLoanType
            }
            if (textDue != null) {
                maturityDate = textDue.toString()
                loanType = LoanType.FIXED_TERM
                val currentLending = lendingDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                if (currentLending != null && currentLending.isAfter(ledger.today)) {
                    lendingDate = null
                }
                if (lendingDate == null) {
                    val pastHit = EntityExtractor.findAllTextDateHits(userText, ledger.today)
                        .firstOrNull { !it.date.isAfter(ledger.today) && it.date != textDue }
                    if (pastHit != null) lendingDate = pastHit.date.toString()
                }
            }
            val askingCompounding = recentTurns.any {
                it.contains("added to the balance", ignoreCase = true) || it.contains("ब्याज कितनी बार जोड़ा जाए")
            }
            if (!askingCompounding) {
                val replyRate = bareRateReply ?: EntityExtractor.extractRateFromText(userText)
                if (bareRateReply != null) {
                    rate = bareRateReply.first
                    ratePeriod = bareRateReply.second
                } else {
                    replyRate?.let { (r, p) ->
                        rate = r
                        if (ratePeriod == null && p != null) ratePeriod = p
                    }
                    if (ratePeriod == null) ratePeriod = EntityExtractor.parseRatePeriodOnlyFromText(userText)
                }
            }
            val textInterestType = EntityExtractor.parseInterestTypeFromText(userText)
            if (interestType == null) {
                interestType = textInterestType
            } else if (interestType == InterestCalculationType.COMPOUND &&
                textInterestType != InterestCalculationType.COMPOUND &&
                userTurns.none { EntityExtractor.parseInterestTypeFromText(it) == InterestCalculationType.COMPOUND }
            ) {
                // Prevent small local models from guessing compound interest when neither user text nor prior turns mentioned it.
                interestType = null
                compounding = null
            }
            val textCompounding = EntityExtractor.parseExplicitCompoundingInStatement(userText)
            if (compounding == null) {
                compounding = textCompounding
            } else if (textCompounding == null && userTurns.none { EntityExtractor.parseExplicitCompoundingInStatement(it) != null }) {
                // Prevent small local models from guessing compounding frequency when the user did not specify one.
                compounding = null
            }
            if (principalPaise == null && !answeringRatePrompt && !EntityExtractor.userTextContainsRateOrDateOnly(userText)) {
                principalPaise = EntityExtractor.extractExplicitRupeesPaise(userText)
            }
            if (GrammaticalRoleAnalyzer.looksLikeCreateLoanStatement(userText)) {
                val rec = resolver.recoverExplicitBorrower(Interpretation(IntentType.CREATE_LOAN), userText, GrammaticalRoleAnalyzer.hasAllLoansCue(userText))
                val explicitName = rec.entities.borrowerName ?: EntityExtractor.extractBorrowerNameFromLoanText(userText)
                if (borrowerName == null && resolvedBorrowerId == null) {
                    borrowerName = explicitName
                    resolvedBorrowerId = rec.resolvedBorrowerId
                } else if (borrowerName != null &&
                    (!EntityResolver.nameAppearsIn(userText, borrowerName) ||
                        (explicitName != null && !userText.contains(borrowerName, ignoreCase = true))) &&
                    (explicitName != null || rec.resolvedBorrowerId != null)
                ) {
                    borrowerName = explicitName
                    resolvedBorrowerId = rec.resolvedBorrowerId
                }
            } else if (borrowerName == null && resolvedBorrowerId == null) {
                val rec = resolver.recoverExplicitBorrower(Interpretation(IntentType.CREATE_LOAN), userText, GrammaticalRoleAnalyzer.hasAllLoansCue(userText))
                borrowerName = rec.entities.borrowerName
                resolvedBorrowerId = rec.resolvedBorrowerId
                if (borrowerName == null && resolvedBorrowerId == null) {
                    borrowerName = EntityExtractor.extractBorrowerNameFromLoanText(userText)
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
                val isUserLoanTurn = GrammaticalRoleAnalyzer.looksLikeCreateLoanStatement(turn) || looksLikeLoanTermFollowUp(turn, emptyList())
                if (!isAssistantPrompt && !isUserLoanTurn) break
                if (borrowerName == null && resolvedBorrowerId == null) {
                    val rec = resolver.recoverExplicitBorrower(Interpretation(IntentType.CREATE_LOAN), turn, GrammaticalRoleAnalyzer.hasAllLoansCue(turn))
                    borrowerName = rec.entities.borrowerName ?: EntityExtractor.extractBorrowerNameFromLoanText(turn)
                    resolvedBorrowerId = rec.resolvedBorrowerId
                }
                if (!isAssistantPrompt || !turn.contains("for example", ignoreCase = true)) {
                    if (principalPaise == null && !isAskingInterestRateQuestion(turn) && !EntityExtractor.userTextContainsRateOrDateOnly(turn)) {
                        EntityExtractor.extractExplicitRupeesPaise(turn)?.let { principalPaise = it }
                    }
                    if (maturityDate == null && !isAssistantPrompt) {
                        EntityExtractor.extractLoanDueDateFromText(turn, baseDate, ledger.today)?.let {
                            maturityDate = it.toString()
                            loanType = LoanType.FIXED_TERM
                        }
                    }
                    if (lendingDate == null && !isAssistantPrompt) {
                        EntityExtractor.findAllTextDateHits(turn, ledger.today)
                            .firstOrNull { !it.date.isAfter(ledger.today) && it.date.toString() != maturityDate }?.let { past ->
                                lendingDate = past.date.toString()
                            }
                    }
                }
                if (rate == null || ratePeriod == null) {
                    EntityExtractor.extractRateFromText(turn)?.let { (r, p) ->
                        if (rate == null) rate = r
                        if (ratePeriod == null && p != null) ratePeriod = p
                    }
                    if (ratePeriod == null && !isAssistantPrompt) ratePeriod = EntityExtractor.parseRatePeriodOnlyFromText(turn)
                }
                if (interestType == null && !isAssistantPrompt) interestType = EntityExtractor.parseInterestTypeFromText(turn)
                if (compounding == null && !isAssistantPrompt) compounding = EntityExtractor.parseExplicitCompoundingInStatement(turn)
                if (loanType == null && !isAssistantPrompt) loanType = EntityExtractor.parseLoanTypeFromText(turn)
                if (loanType == null && turn.contains("fixed-term loan due", ignoreCase = true)) {
                    loanType = LoanType.FIXED_TERM
                }
            }
        }

        // Guard against small local models copying the prompt example rate ("18") when no user turn stated 18%,
        // or hallucinating an interest_period (e.g. DAILY) when the user stated a rate without any period.
        val activeLoanUserTexts = if (userText.isNotBlank()) {
            buildList {
                add(userText)
                for (turn in recentTurns) {
                    val isAssistantPrompt = looksLikeCreateLoanClarificationMessage(turn)
                    val isUserLoanTurn = GrammaticalRoleAnalyzer.looksLikeCreateLoanStatement(turn) || looksLikeLoanTermFollowUp(turn, emptyList())
                    if (!isAssistantPrompt && !isUserLoanTurn) break
                    if (!isAssistantPrompt) add(turn)
                }
            }
        } else {
            emptyList()
        }
        val currentRate = rate
        if (userText.isNotBlank() && currentRate != null && currentRate == "18") {
            val rateStatedInUserText = activeLoanUserTexts.any { t ->
                val hasInterestCue = EntityExtractor.mentionsRateWord(t) ||
                    t.contains("byaaj", ignoreCase = true) ||
                    t.contains("byaj", ignoreCase = true) ||
                    t.contains("interest", ignoreCase = true) ||
                    t.contains("ब्याज") ||
                    t.contains("परसेंट") ||
                    answeringRatePrompt
                EntityExtractor.extractRateFromText(t) != null ||
                    (hasInterestCue && EntityExtractor.textMentionsRateValue(t, currentRate))
            }
            if (!rateStatedInUserText) {
                rate = null
                ratePeriod = null
            }
        }
        if (userText.isNotBlank() && ratePeriod != null &&
            (rate == "0" || ratePeriod == InterestRatePeriod.DAILY || i.intent != IntentType.CREATE_LOAN || answeringRatePrompt)
        ) {
            val userExplicitlyStatedRate = bareRateReply != null || activeLoanUserTexts.any { EntityExtractor.extractRateFromText(it) != null }
            val anyPeriodMentioned = activeLoanUserTexts.any { EntityExtractor.mentionsAnyRatePeriod(it) }
            if (userExplicitlyStatedRate && !anyPeriodMentioned) {
                ratePeriod = null
            }
        }

        val cleanedInvalid = if (userText.isNotBlank()) {
            e.invalidFields.filterNot { field ->
                (field == "currency" && EntityExtractor.detectUnsupportedCurrency(userText) == null) ||
                    ((field == "principal" || field == "amount") && principalPaise != null) ||
                    (field == "interest_rate" && rate != null)
            }
        } else {
            e.invalidFields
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
                invalidFields = cleanedInvalid,
            ),
            resolvedBorrowerId = resolvedBorrowerId,
        )
    }

    /**
     * Handles questions or term tweaks referencing an unconfirmed [ProposedAction] still awaiting user confirmation,
     * never touching a different borrower or auto-confirming any ledger mutation.
     */
    suspend fun handlePendingProposalTurn(
        i: Interpretation,
        userText: String,
        recentTurns: List<String>,
        pending: ProposedAction,
        hi: Boolean,
    ): PendingTurnOutcome? {
        val trimmed = userText.trim()
        if (trimmed.isEmpty()) return null
        if (resolver.hasDifferentExistingBorrower(userText, pending)) return null

        when (pending) {
            is CreateLoanAction -> {
                val basePending = pending.toInterpretation().copy(resolvedLoanId = IntentValidator.UPDATE_PENDING)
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
                                AiStrings.tr(hi, "Keep Open-ended (no fixed due date)", "अनिश्चित अवधि ही रखें (कोई तय तिथि नहीं)"),
                                basePending.copy(entities = basePending.entities.copy(loanType = LoanType.OPEN_ENDED, maturityDate = null)),
                            ),
                            Choice(
                                AiStrings.tr(hi, "Make Fixed-term — 3 months (${DateFormatter.format(threeM, false)})", "नियत अवधि — 3 महीने (${DateFormatter.format(threeM, true)})"),
                                basePending.copy(entities = basePending.entities.copy(loanType = LoanType.FIXED_TERM, maturityDate = threeM.toString())),
                            ),
                            Choice(
                                AiStrings.tr(hi, "Make Fixed-term — 6 months (${DateFormatter.format(sixM, false)})", "नियत अवधि — 6 महीने (${DateFormatter.format(sixM, true)})"),
                                basePending.copy(entities = basePending.entities.copy(loanType = LoanType.FIXED_TERM, maturityDate = sixM.toString())),
                            ),
                            Choice(
                                AiStrings.tr(hi, "Make Fixed-term — 1 year (${DateFormatter.format(oneY, false)})", "नियत अवधि — 1 साल (${DateFormatter.format(oneY, true)})"),
                                basePending.copy(entities = basePending.entities.copy(loanType = LoanType.FIXED_TERM, maturityDate = oneY.toString())),
                            ),
                            Choice(
                                AiStrings.tr(hi, "Make Fixed-term (another due date)", "नियत अवधि (कोई अन्य तिथि)"),
                                basePending.copy(entities = basePending.entities.copy(loanType = LoanType.FIXED_TERM, maturityDate = null)),
                            ),
                        )
                        return PendingTurnOutcome.Resolved(
                            Understanding.Clarify(
                                AiStrings.tr(
                                    hi,
                                    "This pending loan for ${pending.borrowerName} (${Money.ofPaise(pending.principalPaise).formatInr()} at $rateLabel, $calcDesc) is currently Open-ended (no fixed due date). Would you like to keep it open-ended or switch it to a fixed-term loan?",
                                    "${pending.borrowerName} के लिए यह प्रतीक्षारत कर्ज़ (${Money.ofPaise(pending.principalPaise).formatInr()}, $rateLabel, $calcDesc) अभी अनिश्चित अवधि का है (कोई तय अंतिम तिथि नहीं)। क्या आप इसे अनिश्चित अवधि ही रखना चाहते हैं या नियत अवधि वाला बनाना चाहते हैं?",
                                ),
                                choices,
                            ),
                        )
                    } else {
                        val due = pending.maturityDate?.let { DateFormatter.format(LocalDate.parse(it), hi) }.orEmpty()
                        val choices = listOf(
                            Choice(
                                AiStrings.tr(hi, "Keep Fixed-term (due $due)", "नियत अवधि ही रखें (अंतिम तिथि $due)"),
                                basePending.copy(entities = basePending.entities.copy(loanType = LoanType.FIXED_TERM)),
                            ),
                            Choice(
                                AiStrings.tr(hi, "Switch to Open-ended (no fixed date)", "अनिश्चित अवधि करें (कोई तय तिथि नहीं)"),
                                basePending.copy(entities = basePending.entities.copy(loanType = LoanType.OPEN_ENDED, maturityDate = null)),
                            ),
                            Choice(
                                AiStrings.tr(hi, "Change due date", "अंतिम तिथि बदलें"),
                                basePending.copy(entities = basePending.entities.copy(loanType = LoanType.FIXED_TERM, maturityDate = null)),
                            ),
                        )
                        return PendingTurnOutcome.Resolved(
                            Understanding.Clarify(
                                AiStrings.tr(
                                    hi,
                                    "This pending loan for ${pending.borrowerName} (${Money.ofPaise(pending.principalPaise).formatInr()} at $rateLabel, $calcDesc) is Fixed-term (due on $due). Keep it fixed-term or switch it?",
                                    "${pending.borrowerName} के लिए यह प्रतीक्षारत कर्ज़ नियत अवधि वाला है (अंतिम तिथि $due)। इसे ऐसे ही रखें या बदलें?",
                                ),
                                choices,
                            ),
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
                    return PendingTurnOutcome.Resolved(
                        Understanding.Clarify(
                            AiStrings.tr(
                                hi,
                                if (isComp) "This pending loan for ${pending.borrowerName} uses Compound interest (${pending.compounding.name.lowercase()}). Keep compound or switch to simple?"
                                else "This pending loan for ${pending.borrowerName} uses Simple interest. Keep simple or switch to compound?",
                                if (isComp) "${pending.borrowerName} के इस प्रतीक्षारत कर्ज़ में चक्रवृद्धि ब्याज लागू है। इसे ऐसे ही रखें या साधारण ब्याज करें?"
                                else "${pending.borrowerName} के इस प्रतीक्षारत कर्ज़ में साधारण ब्याज लागू है। इसे ऐसे ही रखें या चक्रवृद्धि ब्याज करें?",
                            ),
                            choices,
                        ),
                    )
                }

                // If user asks future projection on this unconfirmed loan, compute via Stage 2 calculator without saving.
                val mentionsPendingBorrowerOrThis = NameMatcher.mentionsBorrower(userText, pending.borrowerName) || GrammaticalRoleAnalyzer.REFERENCES_THIS_LOAN_CUE.containsMatchIn(userText)
                val targetDate = EntityExtractor.resolveTextDate(userText, ledger.today) ?: i.entities.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                if (mentionsPendingBorrowerOrThis &&
                    (GrammaticalRoleAnalyzer.looksLikeInterestQuery(userText) || GrammaticalRoleAnalyzer.looksLikeBalanceQuery(userText)) &&
                    targetDate != null &&
                    !targetDate.isBefore(lending) &&
                    !GrammaticalRoleAnalyzer.looksLikeCreateLoanStatement(userText)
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
                        return PendingTurnOutcome.Resolved(
                            Understanding.Reply(
                                AiStrings.tr(
                                    hi,
                                    "If you confirm this loan for ${pending.borrowerName}, by ${DateFormatter.format(targetDate)} the total owed would be ${bal.totalOutstanding.formatInr()} (${bal.outstandingPrincipal.formatInr()} principal + ${bal.totalInterest.formatInr()} interest). Tap Confirm above when you're ready to save it.",
                                    "यदि आप ${pending.borrowerName} का यह कर्ज़ पुष्टि करते हैं, तो ${DateFormatter.format(targetDate, true)} तक कुल बकाया ${bal.totalOutstanding.formatInr()} होगा (मूलधन ${bal.outstandingPrincipal.formatInr()} + ब्याज ${bal.totalInterest.formatInr()})। सहेजने के लिए ऊपर पुष्टि करें दबाएँ।",
                                ),
                            ),
                        )
                    }
                }

                // Direct modification to the pending CreateLoanAction.
                val isShortConditionOrEdit = !GrammaticalRoleAnalyzer.looksLikeCreateLoanStatement(userText) && (
                    i.intent == IntentType.EDIT_LOAN ||
                        GrammaticalRoleAnalyzer.REFERENCES_THIS_LOAN_CUE.containsMatchIn(userText) ||
                        EntityExtractor.parseLoanTypeFromText(userText) != null ||
                        EntityExtractor.parseInterestTypeFromText(userText) != null ||
                        EntityExtractor.parseCompoundingFromText(userText) != null ||
                        EntityExtractor.extractLoanDueDateFromText(userText, lending, ledger.today) != null ||
                        (GrammaticalRoleAnalyzer.looksLikeEditRequest(userText) && (i.entities.rate != null || i.entities.principalPaise != null || i.entities.amountPaise != null || EntityExtractor.extractRateFromText(userText) != null || EntityExtractor.extractExplicitRupeesPaise(userText) != null)) ||
                        ((i.intent == IntentType.CLARIFICATION_REQUIRED || i.intent == IntentType.UNKNOWN_INTENT || i.intent == IntentType.GENERAL_QUESTION) && looksLikeLoanTermFollowUp(userText, recentTurns))
                    )
                if (isShortConditionOrEdit) {
                    val newMaturity = i.entities.maturityDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                        ?: EntityExtractor.extractLoanDueDateFromText(userText, lending, ledger.today)
                    val parsedType = EntityExtractor.parseLoanTypeFromText(userText) ?: i.entities.loanType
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
                    val newRatePair = EntityExtractor.extractRateFromText(userText)
                    val newCalc = EntityExtractor.parseInterestTypeFromText(userText) ?: i.entities.interestType ?: basePending.entities.interestType
                    val newComp = EntityExtractor.parseCompoundingFromText(userText) ?: i.entities.compounding ?: basePending.entities.compounding
                    val newPrincipal = i.entities.principalPaise ?: i.entities.amountPaise
                        ?: if (GrammaticalRoleAnalyzer.looksLikeEditRequest(userText) || EntityExtractor.extractExplicitRupeesPaise(userText) != null && !EntityExtractor.userTextContainsRateOrDateOnly(userText)) {
                            EntityExtractor.extractExplicitRupeesPaise(userText)
                        } else null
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
                    return PendingTurnOutcome.DispatchCreateLoan(updated)
                }
            }
            is RecordRepaymentAction -> {
                val basisOverride = i.entities.interestBasis ?: EntityExtractor.parsePrincipalBasisFromText(userText)
                val amtOverride = i.entities.amountPaise ?: i.entities.principalPaise
                val looksLikeModifyPending = basisOverride != null ||
                    ((i.intent == IntentType.EDIT_LOAN || GrammaticalRoleAnalyzer.looksLikeEditRequest(userText) || GrammaticalRoleAnalyzer.REFERENCES_THIS_LOAN_CUE.containsMatchIn(userText)) &&
                        (amtOverride != null || i.entities.date != null || EntityExtractor.resolveExplicitPastOrTodayDateFromText(userText, ledger.today, "") != null))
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
                    return PendingTurnOutcome.DispatchRecordRepayment(updated)
                }
            }
            is EditLoanAction -> {
                if (i.intent == IntentType.EDIT_LOAN && (i.entities.borrowerName == null || NameMatcher.mentionsBorrower(userText, pending.borrowerName) || GrammaticalRoleAnalyzer.REFERENCES_THIS_LOAN_CUE.containsMatchIn(userText))) {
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
                    return PendingTurnOutcome.DispatchEditLoan(merged)
                }
            }
            is AddBorrowerAction -> Unit
        }
        return null
    }

    companion object {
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
            "अनिश्चित अवधि है या नियत अवधि",
            "fixed-term loan due for repayment",
            "फिक्स्ड लोन कब तक चुकाना है",
            "नियत अवधि कर्ज़ कब तक चुकाना है",
            "when is this loan",
        )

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

        private val PRINCIPAL_BASIS_QUESTION_CUE = listOf(
            "on the remaining balance or the full original amount",
            "बकाया मूलधन पर लगना चाहिए या पूरी मूल राशि पर",
        )

        private val REPAYMENT_ASSISTANT_CUE = listOf(
            "on which date did",
            "किस तारीख को दिए",
            "should interest be calculated on the remaining balance",
            "आगे ब्याज बकाया मूलधन पर लगना चाहिए",
        )

        private val LEDGER_SUMMARY_MESSAGE_CUE = listOf(
            "if fixed-term loan(s) are repaid on their due date",
            "if fixed-term loan(s) close on their due date",
            "assuming no repayments before then",
            "is projected",
            "still owed to you",
            "यदि नियत अवधि वाला लोन देय तिथि पर चुकाया जाता है",
            "यदि नियत अवधि वाला लोन देय तिथि पर बंद हो जाता है",
            "यदि नियत अवधि वाला कर्ज़ देय तिथि पर चुकाया जाता है",
            "यदि नियत अवधि वाला कर्ज़ देय तिथि पर बंद हो जाता है",
            "यदि बीच में कोई भुगतान न हो",
            "अनुमानित हैं",
            "ब्याज बनेगा (",
        )

        private val OPEN_OR_FIXED_WORD_CUE = Regex(
            """\b(open[- ]?ended|open loan|fixed[- ]?term|fixed loan|fixed|loan type|due date)\b""",
            RegexOption.IGNORE_CASE,
        )

        private val SIMPLE_OR_COMPOUND_CUE = Regex(
            """\b(?:simple|compound|compounding)\b|(?<![\p{L}\p{M}])(?:चक्रवृद्धि|साधारण)(?![\p{L}\p{M}])""",
            RegexOption.IGNORE_CASE,
        )

        private val INTERROGATIVE_CUE = Regex(
            """\b(is this|is it|are these|what type|which type|which loan|what is|how does|or a|or not|kya yeh|kya ye|ya )\b|\?""",
            RegexOption.IGNORE_CASE,
        )

        fun looksLikeCreateLoanClarificationMessage(text: String): Boolean {
            val lower = text.lowercase()
            return CREATE_LOAN_ASSISTANT_CUE.any { lower.contains(it) }
        }

        fun isAskingInterestRateQuestion(text: String): Boolean {
            val lower = text.lowercase()
            return lower.contains("what interest rate should i use") || lower.contains("ब्याज दर रखनी है")
        }

        fun looksLikeWhatIfAssistantMessage(text: String): Boolean {
            val lower = text.lowercase()
            return WHAT_IF_ASSISTANT_CUE.any { lower.contains(it) }
        }

        fun looksLikeRepaymentClarificationMessage(text: String): Boolean {
            val lower = text.lowercase()
            return REPAYMENT_ASSISTANT_CUE.any { lower.contains(it) }
        }

        fun looksLikePrincipalBasisQuestion(text: String): Boolean {
            val lower = text.lowercase()
            return PRINCIPAL_BASIS_QUESTION_CUE.any { lower.contains(it) }
        }

        fun isAnsweringPrincipalBasisQuestion(userText: String, recentTurns: List<String>): Boolean {
            if (userText.isBlank() || recentTurns.isEmpty()) return false
            if (GrammaticalRoleAnalyzer.looksLikeExplicitRepaymentStatement(userText) ||
                GrammaticalRoleAnalyzer.looksLikeCreateLoanStatement(userText) ||
                GrammaticalRoleAnalyzer.isFutureRepaymentPromise(userText)
            ) return false
            val prev = recentTurns.firstOrNull { it.isNotBlank() } ?: return false
            return looksLikePrincipalBasisQuestion(prev) &&
                EntityExtractor.parsePrincipalBasisFromText(userText, allowPayoffPhrase = true) != null
        }

        fun resolvePrincipalBasis(userText: String, recentTurns: List<String>): InterestPrincipalBasis? =
            EntityExtractor.parsePrincipalBasisFromText(
                userText,
                allowPayoffPhrase = isAnsweringPrincipalBasisQuestion(userText, recentTurns),
            )

        fun looksLikeLedgerSummaryMessage(text: String): Boolean {
            if (text.isBlank()) return false
            val lower = text.lowercase()
            return LEDGER_SUMMARY_MESSAGE_CUE.any { lower.contains(it) }
        }

        fun isContinuingCreateLoanConversation(userText: String, recentTurns: List<String>): Boolean {
            if (userText.isBlank() || recentTurns.isEmpty()) return false
            val prev = recentTurns.firstOrNull { it.isNotBlank() } ?: return false
            if (!looksLikeCreateLoanClarificationMessage(prev)) return false
            if (GrammaticalRoleAnalyzer.hasNewLoanCue(userText) || GrammaticalRoleAnalyzer.looksLikeCreateLoanStatement(userText)) {
                val explicit = EntityExtractor.extractBorrowerNameFromLoanText(userText)
                if (explicit != null && !EntityResolver.nameAppearsIn(prev, explicit)) {
                    val prevUserLoan = recentTurns.firstOrNull { GrammaticalRoleAnalyzer.looksLikeCreateLoanStatement(it) }
                    val prevBorrower = prevUserLoan?.let(EntityExtractor::extractBorrowerNameFromLoanText)
                    if (prevBorrower != null && !EntityResolver.nameAppearsIn(userText, prevBorrower)) return false
                }
                return true
            }
            if (GrammaticalRoleAnalyzer.looksLikeInterestQuery(userText) ||
                GrammaticalRoleAnalyzer.looksLikeLoanDetailsQuery(userText) ||
                GrammaticalRoleAnalyzer.looksLikeRepaymentHistoryQuery(userText) ||
                GrammaticalRoleAnalyzer.looksLikeBalanceQuery(userText) ||
                GrammaticalRoleAnalyzer.looksLikePortfolioQuery(userText) ||
                GrammaticalRoleAnalyzer.QUESTION_START_OR_INTERROGATIVE.containsMatchIn(userText)
            ) return false
            return looksLikeLoanTermFollowUp(userText, recentTurns)
        }

        fun looksLikeLoanTermFollowUp(userText: String, recentTurns: List<String>): Boolean {
            if (userText.isBlank()) return false
            if (EntityExtractor.parseLoanTypeFromText(userText) != null ||
                EntityExtractor.parseInterestTypeFromText(userText) != null ||
                EntityExtractor.parseCompoundingFromText(userText) != null ||
                EntityExtractor.parseRatePeriodOnlyFromText(userText) != null ||
                EntityExtractor.extractRateFromText(userText) != null ||
                EntityExtractor.extractExplicitRupeesPaise(userText) != null ||
                EntityExtractor.hasStandaloneDuration(userText) ||
                EntityExtractor.userTextContainsDateHint(userText)
            ) return true
            return recentTurns.firstOrNull()?.let(::looksLikeCreateLoanClarificationMessage) == true &&
                userText.trim().split(Regex("\\s+")).size <= 5
        }

        fun isAskingOpenEndedOrFixed(text: String): Boolean {
            if (text.isBlank()) return false
            val hasOpen = EntityExtractor.containsOpenEndedCue(text)
            val hasFixed = EntityExtractor.containsFixedTermCue(text)
            if (hasOpen && hasFixed) return true
            return (OPEN_OR_FIXED_WORD_CUE.containsMatchIn(text) || hasOpen || hasFixed) &&
                INTERROGATIVE_CUE.containsMatchIn(text)
        }

        fun looksLikeExplicitChangeToLoanType(text: String): Boolean =
            text.isNotBlank() && GrammaticalRoleAnalyzer.EDIT_CUE.containsMatchIn(text) && !INTERROGATIVE_CUE.containsMatchIn(text)

        fun isAskingSimpleOrCompound(text: String): Boolean =
            text.isNotBlank() && SIMPLE_OR_COMPOUND_CUE.containsMatchIn(text) && (INTERROGATIVE_CUE.containsMatchIn(text) || text.contains(" or ", true) || text.contains(" या "))

        fun isContinuingRepaymentConversation(userText: String, recentTurns: List<String>): Boolean {
            if (userText.isBlank() || recentTurns.isEmpty()) return false
            if (GrammaticalRoleAnalyzer.isNegatedNonPaymentStatement(userText) ||
                GrammaticalRoleAnalyzer.hasAllLoansCue(userText) ||
                GrammaticalRoleAnalyzer.looksLikeInterestQuery(userText) ||
                GrammaticalRoleAnalyzer.looksLikeLoanDetailsQuery(userText) ||
                GrammaticalRoleAnalyzer.looksLikeRepaymentHistoryQuery(userText) ||
                GrammaticalRoleAnalyzer.looksLikeBalanceQuery(userText)
            ) return false
            val prev = recentTurns.firstOrNull { it.isNotBlank() } ?: return false
            if (!looksLikeRepaymentClarificationMessage(prev)) return false
            return EntityExtractor.userTextContainsDateHint(userText) ||
                EntityExtractor.hasNumericCueForAmount(userText) ||
                resolvePrincipalBasis(userText, recentTurns) != null ||
                userText.trim().split(Regex("\\s+")).size <= 5
        }

        fun isContinuingWhatIfConversation(userText: String, recentTurns: List<String>): Boolean {
            if (userText.isBlank() || recentTurns.isEmpty()) return false
            val answeringBasis = isAnsweringPrincipalBasisQuestion(userText, recentTurns)
            if (GrammaticalRoleAnalyzer.isNegatedNonPaymentHypothetical(userText) ||
                GrammaticalRoleAnalyzer.looksLikeExplicitRepaymentStatement(userText) ||
                GrammaticalRoleAnalyzer.looksLikeCreateLoanStatement(userText) ||
                GrammaticalRoleAnalyzer.isFutureRepaymentPromise(userText) ||
                (EntityExtractor.mentionsFullPayoff(userText) && !answeringBasis)
            ) return false
            val prev = recentTurns.firstOrNull { it.isNotBlank() } ?: return false
            if (looksLikeLedgerSummaryMessage(prev)) return false
            val prevIsWhatIf = looksLikeWhatIfAssistantMessage(prev) || GrammaticalRoleAnalyzer.looksLikeHypotheticalRepayment(prev)
            if (!prevIsWhatIf) return false
            if (resolvePrincipalBasis(userText, recentTurns) != null) return true
            if (GrammaticalRoleAnalyzer.hasAllLoansCue(userText) ||
                GrammaticalRoleAnalyzer.looksLikePortfolioQuery(userText) ||
                GrammaticalRoleAnalyzer.looksLikeInterestQuery(userText) ||
                GrammaticalRoleAnalyzer.looksLikeLoanDetailsQuery(userText) ||
                GrammaticalRoleAnalyzer.looksLikeRepaymentHistoryQuery(userText) ||
                GrammaticalRoleAnalyzer.looksLikeNonInterestSwitch(userText) ||
                GrammaticalRoleAnalyzer.looksLikeBalanceQuery(userText)
            ) return false
            val words = userText.trim().split(Regex("\\s+"))
            return EntityExtractor.userTextContainsDateHint(userText) ||
                EntityExtractor.hasNumericCueForAmount(userText) ||
                GrammaticalRoleAnalyzer.FOLLOW_UP_PREFIX_CUE.containsMatchIn(userText.trim()) ||
                words.size <= 6
        }
    }
}

