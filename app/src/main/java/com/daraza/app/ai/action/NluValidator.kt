package com.daraza.app.ai.action

import com.daraza.app.ai.AiStrings
import com.daraza.app.ai.intent.Entities
import com.daraza.app.ai.intent.EntityExtractor
import com.daraza.app.ai.intent.GrammaticalRoleAnalysis
import com.daraza.app.ai.intent.GrammaticalRoleAnalyzer
import com.daraza.app.ai.intent.IntentRegistry
import com.daraza.app.ai.intent.IntentSpec
import com.daraza.app.ai.intent.IntentType
import com.daraza.app.ai.intent.Interpretation
import com.daraza.app.ai.intent.QueryFocus
import com.daraza.app.ai.intent.TimePeriod
import com.daraza.app.ai.query.InterestUnit
import com.daraza.app.ai.query.LedgerQuery
import com.daraza.app.ai.query.rateLabel
import com.daraza.app.domain.IdGenerator
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.model.BorrowerSummary
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.InterestPrincipalBasis
import com.daraza.app.domain.model.InterestRatePeriod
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

/** Precomputed deterministic extraction & syntax snapshot created concurrently with LLM inference. */
data class PreExtractedSignals(
    val extracted: EntityExtractor.ExtractedEntities,
    val grammar: GrammaticalRoleAnalysis,
)

/** High-level typed outcome category returned by [NluValidator.validateStructured]. */
enum class ValidationStatus {
    VALID_READ_ONLY,
    VALID_MUTATION_PROPOSAL,
    MISSING_REQUIRED_FIELDS,
    AMBIGUOUS,
    INVALID_VALUE,
    UNSUPPORTED_REQUEST,
}

/** Rich validation envelope pairing the screen [Understanding] with its matched [IntentSpec] and signals. */
data class NluValidationResult(
    val status: ValidationStatus,
    val understanding: Understanding,
    val spec: IntentSpec,
    val extracted: EntityExtractor.ExtractedEntities?,
    val grammar: GrammaticalRoleAnalysis?,
    val missingFields: List<String> = emptyList(),
)

/**
 * Authoritative validation & routing layer backed by [EntityExtractor], [GrammaticalRoleAnalyzer],
 * [EntityResolver], [ContextManager], and [IntentRegistry].
 * Never writes to Room, never lets an LLM compute interest/allocations, and requires confirmation for all mutations.
 */
class NluValidator(
    private val ledger: LedgerGateway,
    private val ids: IdGenerator = IdGenerator.Uuid,
    private val isHindi: suspend () -> Boolean = { false },
) {
    val resolver = EntityResolver(ledger)
    val context = ContextManager(ledger, resolver)

    suspend fun validate(
        interpretation: Interpretation,
        userText: String = "",
        priorUserText: String = "",
        priorConversation: List<String> = emptyList(),
        pendingProposal: ProposedAction? = null,
        fromChoice: Boolean = false,
        preExtracted: PreExtractedSignals? = null,
        forceHindi: Boolean? = null,
    ): Understanding = validateStructured(
        interpretation = interpretation,
        userText = userText,
        priorUserText = priorUserText,
        priorConversation = priorConversation,
        pendingProposal = pendingProposal,
        fromChoice = fromChoice,
        preExtracted = preExtracted,
        forceHindi = forceHindi,
    ).understanding

    suspend fun validateStructured(
        interpretation: Interpretation,
        userText: String = "",
        priorUserText: String = "",
        priorConversation: List<String> = emptyList(),
        pendingProposal: ProposedAction? = null,
        fromChoice: Boolean = false,
        preExtracted: PreExtractedSignals? = null,
        forceHindi: Boolean? = null,
    ): NluValidationResult {
        val signals = preExtracted ?: if (userText.isNotBlank() && !fromChoice) {
            PreExtractedSignals(
                extracted = EntityExtractor.extractAll(userText, ledger.today, priorUserText),
                grammar = GrammaticalRoleAnalyzer.analyze(userText),
            )
        } else {
            null
        }
        val understanding = validateInternal(
            interpretation = interpretation,
            userText = userText,
            priorUserText = priorUserText,
            priorConversation = priorConversation,
            pendingProposal = pendingProposal,
            fromChoice = fromChoice,
            grammar = signals?.grammar,
            forceHindi = forceHindi,
        )
        val spec = IntentRegistry.specFor(interpretation.intent)
        val declaredMissing = IntentRegistry.missingRequiredFields(interpretation)
        val status = when (understanding) {
            is Understanding.Query, is Understanding.Reply -> ValidationStatus.VALID_READ_ONLY
            is Understanding.Propose -> ValidationStatus.VALID_MUTATION_PROPOSAL
            is Understanding.Clarify -> if (understanding.choices.isNotEmpty() && declaredMissing.isEmpty()) {
                ValidationStatus.AMBIGUOUS
            } else {
                ValidationStatus.MISSING_REQUIRED_FIELDS
            }
            is Understanding.Reject -> if (interpretation.intent == IntentType.UNKNOWN_INTENT) {
                ValidationStatus.UNSUPPORTED_REQUEST
            } else {
                ValidationStatus.INVALID_VALUE
            }
        }
        return NluValidationResult(
            status = status,
            understanding = understanding,
            spec = spec,
            extracted = signals?.extracted,
            grammar = signals?.grammar,
            missingFields = if (understanding is Understanding.Clarify) declaredMissing else emptyList(),
        )
    }

    private suspend fun validateInternal(
        interpretation: Interpretation,
        userText: String,
        priorUserText: String,
        priorConversation: List<String>,
        pendingProposal: ProposedAction?,
        fromChoice: Boolean,
        grammar: GrammaticalRoleAnalysis?,
        forceHindi: Boolean? = null,
    ): Understanding {
        val hi = forceHindi ?: isHindi()
        val (rawI, ctx) = context.buildContext(interpretation, userText, priorUserText, priorConversation, fromChoice)
        val activeUserText = ctx.activeUserText
        val unsupportedCurrencyInText = (userText.isNotBlank() && EntityExtractor.detectUnsupportedCurrency(userText) != null) ||
            (activeUserText.isNotBlank() && EntityExtractor.detectUnsupportedCurrency(activeUserText) != null)
        if (unsupportedCurrencyInText || (userText.isBlank() && activeUserText.isBlank() && "currency" in rawI.entities.invalidFields)) {
            return Understanding.Reject(AiStrings.tr(hi, "Daraza keeps records in Indian rupees (₹) only.", "Daraza केवल भारतीय रुपये (₹) में हिसाब रखता है।"))
        }
        // User spoke INR with no foreign currency: clear any hallucinated JSON `currency` flag before Choice buttons carry entities to Turn 2.
        val i = if ((userText.isNotBlank() || activeUserText.isNotBlank()) && "currency" in rawI.entities.invalidFields) {
            rawI.copy(entities = rawI.entities.copy(invalidFields = rawI.entities.invalidFields.filterNot { it == "currency" }))
        } else {
            rawI
        }
        val e = i.entities
        val activePriorUserText = ctx.activePriorUserText
        val recentTurns = ctx.recentTurns
        val activeGrammar = grammar ?: if (activeUserText.isNotBlank()) GrammaticalRoleAnalyzer.analyze(activeUserText) else null

        if (!fromChoice && pendingProposal != null && activeUserText.isNotBlank()) {
            when (val outcome = context.handlePendingProposalTurn(i, activeUserText, recentTurns, pendingProposal, hi)) {
                is PendingTurnOutcome.Resolved -> return outcome.understanding
                is PendingTurnOutcome.DispatchCreateLoan -> return createLoan(outcome.interpretation, activeUserText, pendingProposal = null, hi = hi)
                is PendingTurnOutcome.DispatchRecordRepayment -> return recordRepayment(outcome.interpretation, activeUserText, recentTurns, hi)
                is PendingTurnOutcome.DispatchEditLoan -> return editLoan(outcome.interpretation, activeUserText, recentTurns, hi)
                null -> Unit
            }
        }

        val isCreateStmt = activeGrammar?.isCreateLoanStatement == true
        val isEditReq = activeGrammar?.isEditRequest == true
        val isNewLoan = activeGrammar?.hasNewLoanCue == true
        val isRepayStmt = activeGrammar?.isExplicitRepaymentStatement == true
        val isWhatIfStmt = activeGrammar?.isHypotheticalRepayment == true
        val isNegatedNoPay = activeGrammar?.isNegatedNonPaymentHypothetical == true
        val isSpeakerBorrowed = activeGrammar?.isSpeakerBorrowedStatement == true
        val isOutstandingObligation = activeGrammar?.isOutstandingObligation == true
        val isHypotheticalRateCmp = activeGrammar?.isHypotheticalRateComparison == true
        val isCloseLoanReq = activeGrammar?.isCloseLoanRequest == true
        val isFuturePromise = activeGrammar?.isFutureRepaymentPromise == true
        val isInterestQ = activeGrammar?.isInterestQuery == true
        val isBalanceQ = activeGrammar?.isBalanceQuery == true
        val isLoanDetailsQ = activeGrammar?.isLoanDetailsQuery == true
        val isPortfolioQ = activeGrammar?.isPortfolioQuery == true
        val isAllLoans = activeGrammar?.hasAllLoansCue == true
        val isQuestion = activeGrammar?.isQuestionOrInterrogative == true

        val explicitEdit = (isEditReq || (i.intent == IntentType.EDIT_LOAN && !isCreateStmt)) &&
            !isRepayStmt && !isHypotheticalRateCmp && !isCloseLoanReq && !isSpeakerBorrowed && !isOutstandingObligation
        val explicitAddBorrower = i.intent == IntentType.ADD_BORROWER && !isCreateStmt && !isSpeakerBorrowed
        if (!fromChoice && pendingProposal == null && activeUserText.isNotBlank()) {
            val multiClauses = EntityExtractor.extractMultipleLoanClauses(activeUserText, ledger.today)
            if (multiClauses.size < 2 && !isWhatIfStmt && !isFuturePromise) {
                val multiRepays = EntityExtractor.extractMultipleRepaymentClauses(activeUserText, ledger.today)
                if (multiRepays.size >= 2) {
                    val choices = multiRepays.map { c ->
                        val amtLabel = Money.ofPaise(c.amountPaise).formatInr()
                        Choice(
                            "$amtLabel (${c.borrowerName})",
                            Interpretation(
                                IntentType.RECORD_REPAYMENT,
                                Entities(
                                    borrowerName = c.borrowerName,
                                    amountPaise = c.amountPaise,
                                    date = c.paymentDate?.toString(),
                                ),
                            ),
                        )
                    }
                    return Understanding.Clarify(
                        AiStrings.tr(
                            hi,
                            "You mentioned ${multiRepays.size} repayments in one message. Daraza records one repayment at a time — which one should we record first?",
                            "आपने एक साथ ${multiRepays.size} भुगतान बताए हैं। एक बार में एक ही भुगतान दर्ज किया जा सकता है — पहले किसका भुगतान दर्ज करना है चुनें:",
                        ),
                        choices,
                    )
                }
            }
            if (multiClauses.size >= 2) {
                val choices = multiClauses.map { c ->
                    val amtLabel = Money.ofPaise(c.principalPaise).formatInr()
                    val label = if (c.rate != null) "${c.borrowerName} — $amtLabel (${c.rate}%)" else "${c.borrowerName} — $amtLabel"
                    Choice(
                        label,
                        Interpretation(
                            intent = IntentType.CREATE_LOAN,
                            resolvedLoanId = IntentValidator.NEW_LOAN,
                            entities = Entities(
                                borrowerName = c.borrowerName,
                                principalPaise = c.principalPaise,
                                rate = c.rate,
                                ratePeriod = c.ratePeriod,
                                interestType = c.interestType,
                                compounding = c.compounding,
                                loanType = c.loanType,
                                maturityDate = c.maturityDate?.toString(),
                                date = c.lendingDate?.toString(),
                            ),
                        ),
                    )
                }
                return Understanding.Clarify(
                    AiStrings.tr(
                        hi,
                        "You mentioned ${multiClauses.size} loans in one message. Daraza confirms one loan at a time — which one should we create first?",
                        "आपने एक साथ ${multiClauses.size} कर्ज़ बताए हैं। एक बार में एक ही कर्ज़ बनाया जा सकता है — पहले किसके लिए कर्ज़ बनाना है चुनें:",
                    ),
                    choices,
                )
            }
        }
        if (!fromChoice && isSpeakerBorrowed) {
            return Understanding.Reject(
                AiStrings.tr(
                    hi,
                    "Daraza tracks money you lent to borrowers, not money you borrowed from someone else. No loan was recorded.",
                    "Daraza केवल आपके द्वारा दूसरों को उधार दिए गए पैसों का हिसाब रखता है, किसी से उधार लिए गए पैसों का नहीं। कोई कर्ज़ दर्ज नहीं किया गया।",
                ),
            )
        }
        if (!fromChoice && isOutstandingObligation && !isCreateStmt && !isRepayStmt) {
            return outstandingQuery(i, activeUserText, ctx.topicPriorUserText, resolveQueryAsOfDate(i, activeUserText, ctx.topicPriorUserText), hi)
        }
        if (!fromChoice && isHypotheticalRateCmp) {
            val borrowerResolved = context.resolveContextualBorrower(i, activeUserText, recentTurns)
            val targetRate = EntityExtractor.extractRateFromText(activeUserText)
            val choices = if (borrowerResolved.entities.borrowerName != null && targetRate != null) {
                val r = targetRate.first
                listOf(
                    Choice(
                        AiStrings.tr(hi, "Change rate to $r% from today", "आज से ब्याज दर $r% करें"),
                        borrowerResolved.copy(
                            intent = IntentType.EDIT_LOAN,
                            entities = borrowerResolved.entities.copy(rate = r, ratePeriod = targetRate.second, date = ledger.today.toString()),
                        ),
                    ),
                )
            } else {
                emptyList()
            }
            return Understanding.Clarify(
                AiStrings.tr(
                    hi,
                    "I didn't change the interest rate because that sounds like a what-if comparison. Automatic rate-comparison preview isn't built into chat yet — tap below only if you want to edit the rate going forward.",
                    "यह अनुमानित तुलना जैसा सवाल है, इसलिए मैंने ब्याज दर नहीं बदली। चैट में स्वतः ब्याज-दर तुलना अभी उपलब्ध नहीं है — आगे से दर बदलने के लिए नीचे चुनें।",
                ),
                choices,
            )
        }
        if (!fromChoice && isCloseLoanReq && !isCreateStmt) {
            return recordRepayment(i.copy(intent = IntentType.RECORD_REPAYMENT, entities = e.copy(amountPaise = null)), activeUserText, recentTurns, hi)
        }

        if (!fromChoice &&
            (isCreateStmt || ContextManager.isContinuingCreateLoanConversation(activeUserText, recentTurns)) &&
            !explicitEdit &&
            !explicitAddBorrower
        ) {
            return createLoanWithContext(i, activeUserText, recentTurns, pendingProposal, hi)
        }

        val topicPriorUserText = ctx.topicPriorUserText
        val effectiveRatePrior = ctx.effectiveRatePrior
        val looksLikeQuestionOrFollowUp = isQuestion ||
            (activeGrammar?.hasFollowUpPrefix == true) ||
            isAllLoans ||
            isPortfolioQ
        if (!fromChoice && activeUserText.isNotBlank() &&
            (!i.intent.changesData || looksLikeQuestionOrFollowUp) &&
            !isCreateStmt &&
            !isRepayStmt &&
            !isNewLoan &&
            !isEditReq &&
            !isWhatIfStmt
        ) {
            interestRateUnit(activeUserText, effectiveRatePrior)?.let { unit ->
                return interestRateQuery(i, unit, activeUserText, effectiveRatePrior, hi)
            }
        }

        if (!fromChoice &&
            isNegatedNoPay &&
            !isNewLoan && !isCreateStmt && !isEditReq && !isRepayStmt
        ) {
            return if (isInterestQ || ctx.carriedInterest) {
                interestSummaryQuery(i, activeUserText, topicPriorUserText, hi)
            } else {
                outstandingQuery(i, activeUserText, topicPriorUserText, resolveQueryAsOfDate(i, activeUserText, topicPriorUserText), hi)
            }
        }

        val priorWhatIf = !fromChoice && ContextManager.isContinuingWhatIfConversation(activeUserText, recentTurns)
        if (!fromChoice &&
            (i.intent == IntentType.SIMULATE_REPAYMENT || isWhatIfStmt || priorWhatIf) &&
            !isNewLoan && !isCreateStmt && !isEditReq && !(isRepayStmt && !isWhatIfStmt)
        ) {
            return simulateRepayment(i, activeUserText, recentTurns, hi)
        }

        // Guard against small local models turning a standalone future promise ("Woh kal lauta dega") into a completed repayment or add_borrower.
        val hasExplicitRate = i.entities.rate != null ||
            (activeUserText.isNotBlank() && EntityExtractor.extractRateFromText(activeUserText) != null)
        if (!fromChoice &&
            isFuturePromise &&
            !isCreateStmt &&
            !isRepayStmt &&
            !hasExplicitRate &&
            !isQuestion
        ) {
            return clarifyFuturePromise(i, activeUserText, recentTurns, hi)
        }

        val hasExplicitBasis = activeUserText.isNotBlank() && ContextManager.resolvePrincipalBasis(activeUserText, recentTurns) != null
        val continuingRepayment = !fromChoice && ContextManager.isContinuingRepaymentConversation(activeUserText, recentTurns)
        if (!fromChoice &&
            (isRepayStmt || continuingRepayment) &&
            !isNewLoan && !isCreateStmt && !isEditReq &&
            ((isRepayStmt && !isQuestion) || (!isInterestQ && !isLoanDetailsQ && (!isBalanceQ || (hasExplicitBasis && !isQuestion))))
        ) {
            return recordRepayment(i, activeUserText, recentTurns, hi)
        }

        val hasExplicitEditTarget = activeUserText.isNotBlank() && (
            EntityExtractor.extractRateFromText(activeUserText) != null ||
                EntityExtractor.parseRatePeriodOnlyFromText(activeUserText) != null ||
                EntityExtractor.extractExplicitRupeesPaise(activeUserText) != null ||
                EntityExtractor.extractLoanDueDateFromText(activeUserText, ledger.today, ledger.today) != null ||
                EntityExtractor.parseLoanTypeFromText(activeUserText) != null
            )
        if (!fromChoice &&
            i.intent != IntentType.CREATE_LOAN &&
            isEditReq &&
            !isCreateStmt &&
            !isRepayStmt &&
            !isWhatIfStmt &&
            !isFuturePromise &&
            !isQuestion &&
            hasExplicitEditTarget
        ) {
            return editLoan(mergeEditFromUserText(i, activeUserText), activeUserText, recentTurns, hi)
        }

        val followUp = ctx.followUp
        val carriedInterest = ctx.carriedInterest
        if (!fromChoice && (i.intent == IntentType.CLARIFICATION_REQUIRED || i.intent == IntentType.UNKNOWN_INTENT || i.intent == IntentType.GENERAL_QUESTION) && followUp) {
            val asOf = resolveQueryAsOfDate(i, activeUserText, topicPriorUserText)
            if (carriedInterest || isInterestQ) {
                return interestSummaryQuery(i, activeUserText, topicPriorUserText, hi)
            }
            if (asOf != null || isAllLoans || isPortfolioQ) {
                return outstandingQuery(i, activeUserText, topicPriorUserText, asOf, hi)
            }
        }
        if (!fromChoice && (i.intent == IntentType.CLARIFICATION_REQUIRED || i.intent == IntentType.UNKNOWN_INTENT || i.intent == IntentType.GENERAL_QUESTION) && activeUserText.isNotBlank()) {
            redirectUnclassifiedBorrowerQuery(i, activeUserText, topicPriorUserText, followUp, carriedInterest, hi)?.let { return it }
        }

        return when (i.intent) {
            IntentType.GENERAL_QUESTION, IntentType.UNKNOWN_INTENT -> handleGeneralOrUnclear(i, activeUserText, clarify = false, hi = hi)
            IntentType.CLARIFICATION_REQUIRED -> handleGeneralOrUnclear(i, activeUserText, clarify = true, hi = hi)
            IntentType.ADD_BORROWER -> addBorrower(i, hi)
            IntentType.CREATE_LOAN -> if (!fromChoice &&
                activeUserText.isNotBlank() &&
                !isCreateStmt &&
                !ContextManager.isContinuingCreateLoanConversation(activeUserText, recentTurns) &&
                !isEditReq &&
                GrammaticalRoleAnalyzer.isQuestionOrInterrogative(activeUserText) &&
                (isBalanceQ || isInterestQ || isLoanDetailsQ)
            ) {
                redirectUnclassifiedBorrowerQuery(i, activeUserText, topicPriorUserText, followUp, carriedInterest, hi)
                    ?: handleGeneralOrUnclear(i, activeUserText, clarify = true, hi = hi)
            } else {
                createLoanWithContext(i, activeUserText, recentTurns, pendingProposal, hi)
            }
            IntentType.EDIT_LOAN -> editLoan(i, activeUserText, recentTurns, hi)
            IntentType.RECORD_REPAYMENT -> if (!fromChoice &&
                activeUserText.isNotBlank() &&
                !isRepayStmt &&
                !continuingRepayment &&
                (GrammaticalRoleAnalyzer.isQuestionOrInterrogative(activeUserText) || GrammaticalRoleAnalyzer.hasFollowUpPrefix(activeUserText) || isAllLoans || isPortfolioQ)
            ) {
                when {
                    carriedInterest || isInterestQ -> interestSummaryQuery(i, activeUserText, topicPriorUserText, hi)
                    followUp || isAllLoans || isPortfolioQ || isBalanceQ ->
                        outstandingQuery(i, activeUserText, topicPriorUserText, resolveQueryAsOfDate(i, activeUserText, topicPriorUserText), hi)
                    else -> redirectUnclassifiedBorrowerQuery(i, activeUserText, topicPriorUserText, followUp, carriedInterest, hi)
                        ?: handleGeneralOrUnclear(i, activeUserText, clarify = true, hi = hi)
                }
            } else {
                recordRepayment(i, activeUserText, recentTurns, hi)
            }
            IntentType.SIMULATE_REPAYMENT -> simulateRepayment(i, activeUserText, recentTurns, hi)
            IntentType.GET_TOTAL_LENT -> {
                val asOf = resolveQueryAsOfDate(i, activeUserText, topicPriorUserText)
                when {
                    isInterestQ || carriedInterest -> interestSummaryQuery(i, activeUserText, topicPriorUserText, hi)
                    !isAllLoans -> routeBorrowerOrDefault(i, activeUserText, topicPriorUserText, followUp, hi, asOf) { Understanding.Query(LedgerQuery.TotalLent) }
                    asOf != null && asOf.isAfter(ledger.today) -> outstandingQuery(i, activeUserText, topicPriorUserText, asOf, hi)
                    else -> Understanding.Query(LedgerQuery.TotalLent)
                }
            }
            IntentType.GET_OVERDUE_LOANS -> Understanding.Query(LedgerQuery.Overdue)
            IntentType.GET_OUTSTANDING_BALANCE -> {
                if (carriedInterest) {
                    interestSummaryQuery(i, activeUserText, topicPriorUserText, hi)
                } else {
                    val asOf = resolveQueryAsOfDate(i, activeUserText, topicPriorUserText)
                    when (val target = resolveQueryScope(i, activeUserText, topicPriorUserText, allowCarryover = followUp)) {
                        is EntityResolver.QueryTarget.Multiple -> Understanding.Query(LedgerQuery.Outstanding(null, asOf, borrowerIds = target.borrowerIds))
                        is EntityResolver.QueryTarget.Single -> resolver.withBorrower(target.interpretation, mutating = false, hi = hi, userText = activeUserText) {
                            if (GrammaticalRoleAnalyzer.looksLikeLoanDetailsQuery(activeUserText) && EntityExtractor.resolveTextDate(activeUserText, ledger.today, topicPriorUserText) == null) {
                                Understanding.Query(LedgerQuery.LoanDetails(it.borrower.id))
                            } else {
                                Understanding.Query(LedgerQuery.Outstanding(it.borrower.id, asOf))
                            }
                        }
                        EntityResolver.QueryTarget.Portfolio -> if (e.focus == QueryFocus.TOP_BORROWER) Understanding.Query(LedgerQuery.TopBorrowers) else Understanding.Query(LedgerQuery.Outstanding(null, asOf))
                    }
                }
            }
            IntentType.GET_BORROWER_DETAILS -> when {
                isInterestQ || carriedInterest -> interestSummaryQuery(i, activeUserText, topicPriorUserText, hi)
                else -> {
                    val explicitDate = EntityExtractor.resolveTextDate(activeUserText, ledger.today, topicPriorUserText)
                    if (explicitDate != null && !isLoanDetailsQ) {
                        outstandingQuery(i, activeUserText, topicPriorUserText, explicitDate, hi)
                    } else {
                        when (val target = resolveQueryScope(i, activeUserText, topicPriorUserText, allowCarryover = followUp)) {
                            is EntityResolver.QueryTarget.Single -> resolver.withBorrower(target.interpretation, mutating = false, hi = hi, userText = activeUserText) { Understanding.Query(borrowerQueryForText(it.borrower.id, activeUserText, preferLoans = isLoanDetailsQ)) }
                            is EntityResolver.QueryTarget.Multiple -> Understanding.Query(LedgerQuery.Outstanding(null, explicitDate, borrowerIds = target.borrowerIds))
                            EntityResolver.QueryTarget.Portfolio -> when {
                                e.focus == QueryFocus.ACTIVE_BORROWER_COUNT -> Understanding.Query(LedgerQuery.ActiveBorrowerCount)
                                resolveQueryAsOfDate(i, activeUserText, activePriorUserText) != null -> outstandingQuery(i, activeUserText, activePriorUserText, resolveQueryAsOfDate(i, activeUserText, activePriorUserText), hi)
                                else -> clarifyMissingField(i, "borrower_name", AiStrings.tr(hi, "Which borrower would you like to know about?", "आप किस उधारकर्ता के बारे में जानना चाहते हैं?"))
                            }
                        }
                    }
                }
            }
            IntentType.GET_LOAN_DETAILS -> when {
                isInterestQ || carriedInterest -> interestSummaryQuery(i, activeUserText, activePriorUserText, hi)
                EntityExtractor.resolveTextDate(activeUserText, ledger.today, activePriorUserText) != null && !isLoanDetailsQ ->
                    outstandingQuery(i, activeUserText, activePriorUserText, EntityExtractor.resolveTextDate(activeUserText, ledger.today, activePriorUserText), hi)
                else -> when (val target = resolveQueryScope(i, activeUserText, activePriorUserText, allowCarryover = followUp)) {
                    is EntityResolver.QueryTarget.Single -> resolver.withBorrower(target.interpretation, mutating = false, hi = hi, userText = activeUserText) { Understanding.Query(LedgerQuery.LoanDetails(it.borrower.id)) }
                    is EntityResolver.QueryTarget.Multiple -> Understanding.Query(LedgerQuery.Outstanding(null, resolveQueryAsOfDate(i, activeUserText, activePriorUserText), borrowerIds = target.borrowerIds))
                    EntityResolver.QueryTarget.Portfolio -> clarifyMissingField(i, "borrower_name", AiStrings.tr(hi, "Which borrower do you mean?", "आप किस उधारकर्ता की बात कर रहे हैं?"))
                }
            }
            IntentType.GET_REPAYMENT_HISTORY -> {
                val recovered = resolver.recoverExplicitBorrower(i, activeUserText, isAllLoans)
                resolver.needsBorrower(recovered, hi, activeUserText) { Understanding.Query(LedgerQuery.RepaymentHistory(it.borrower.id)) }
            }
            IntentType.GET_INTEREST_SUMMARY -> interestSummaryQuery(i, activeUserText, topicPriorUserText, hi)
            IntentType.GET_MONTHLY_SUMMARY -> {
                val explicitDate = EntityExtractor.resolveTextDate(activeUserText, ledger.today, activePriorUserText)
                val asOf = resolveQueryAsOfDate(i, activeUserText, activePriorUserText)
                when {
                    isInterestQ || carriedInterest -> interestSummaryQuery(i, activeUserText, activePriorUserText, hi)
                    !isAllLoans && !GrammaticalRoleAnalyzer.looksLikeExplicitMonthSummary(activeUserText) && resolveQueryScope(i, activeUserText, activePriorUserText, allowCarryover = followUp) !is EntityResolver.QueryTarget.Portfolio ->
                        routeBorrowerOrDefault(i, activeUserText, activePriorUserText, followUp, hi, explicitDate ?: asOf, defaultToLoans = true) {
                            Understanding.Query(LedgerQuery.Monthly(YearMonth.from(ledger.today)))
                        }
                    asOf != null && asOf.isAfter(ledger.today) -> outstandingQuery(i, activeUserText, activePriorUserText, asOf, hi)
                    else -> {
                        val month = e.month?.let { runCatching { YearMonth.parse(it) }.getOrNull() }
                            ?: EntityExtractor.resolveTextDate(activeUserText, ledger.today, activePriorUserText)?.let(YearMonth::from)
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
                    resolver.needsBorrower(i, hi, activeUserText) { bs -> resolver.chooseLoan(i, bs, open = false, hi = hi) { Understanding.Query(LedgerQuery.ExplainInterest(it.loan.id)) } }
                }
            }
        }
    }

    private suspend fun clarifyFuturePromise(
        i: Interpretation,
        userText: String,
        recentTurns: List<String>,
        hi: Boolean,
    ): Understanding {
        val borrowerResolved = context.resolveContextualBorrower(i, userText, recentTurns)
        val rawAmount = context.resolveContextualAmountPaise(borrowerResolved, userText, recentTurns, forWhatIf = true)
        val returnDate = context.resolveWhatIfReturnDate(borrowerResolved, userText, recentTurns)
        val simChoice = Choice(
            AiStrings.tr(hi, "Simulate balance if paid then", "उस तारीख पर भुगतान का अनुमान देखें"),
            borrowerResolved.copy(
                intent = IntentType.SIMULATE_REPAYMENT,
                entities = borrowerResolved.entities.copy(amountPaise = rawAmount, principalPaise = null, date = returnDate?.toString()),
            ),
        )
        return Understanding.Clarify(
            AiStrings.tr(
                hi,
                "It sounds like this payment is promised for later rather than already received. Would you like to simulate how that future payment affects the loan, or did they pay already?",
                "ऐसा लगता है कि यह भुगतान आगे होने वाला वादा है, अभी मिला नहीं है। क्या आप उस तारीख पर भुगतान का अनुमान देखना चाहते हैं, या भुगतान पहले ही हो चुका है?",
            ),
            listOf(simChoice),
        )
    }

    private fun interestRateUnit(text: String, priorText: String): InterestUnit? {
        if (EntityExtractor.mentionsRateWord(text)) return null
        val unit = EntityExtractor.rateUnitIn(text) ?: return context.carriedRateUnit(text, priorText)
        val interestish = GrammaticalRoleAnalyzer.looksLikeInterestQuery(text) || EntityExtractor.looksLikeEarningQuery(text)
        val shortFollowUp = priorText.isNotBlank() && text.trim().split(Regex("\\s+")).size <= 8 &&
            (GrammaticalRoleAnalyzer.looksLikeInterestQuery(priorText) || EntityExtractor.looksLikeEarningQuery(priorText))
        return unit.takeIf { interestish || shortFollowUp }
    }

    private suspend fun interestRateQuery(i: Interpretation, unit: InterestUnit, userText: String, priorUserText: String, hi: Boolean): Understanding {
        val carry = context.looksLikeFollowUpQuery(userText, priorUserText) ||
            (userText.trim().split(Regex("\\s+")).size <= 8 && !GrammaticalRoleAnalyzer.hasAllLoansCue(userText) && !GrammaticalRoleAnalyzer.looksLikePortfolioQuery(userText))
        return when (val target = resolveQueryScope(i, userText, priorUserText, allowCarryover = carry)) {
            is EntityResolver.QueryTarget.Multiple -> Understanding.Query(LedgerQuery.InterestRate(unit, null, target.borrowerIds))
            is EntityResolver.QueryTarget.Single -> resolver.withBorrower(target.interpretation, mutating = false, hi = hi, userText = userText) { Understanding.Query(LedgerQuery.InterestRate(unit, it.borrower.id)) }
            EntityResolver.QueryTarget.Portfolio -> Understanding.Query(LedgerQuery.InterestRate(unit))
        }
    }

    private suspend fun interestSummaryQuery(i: Interpretation, userText: String, priorUserText: String, hi: Boolean): Understanding {
        val followUp = context.looksLikeFollowUpQuery(userText, priorUserText) || looksLikeSingleBorrowerCorrection(i, userText, priorUserText)
        val asOf = resolveQueryAsOfDate(i, userText, priorUserText) ?: if (followUp) EntityExtractor.resolveTextDate(priorUserText, ledger.today) else null
        val period = i.entities.timePeriod ?: TimePeriod.ALL_TIME
        return when (val target = resolveQueryScope(i, userText, priorUserText, allowCarryover = followUp)) {
            is EntityResolver.QueryTarget.Multiple -> Understanding.Query(LedgerQuery.Interest(period, borrowerId = null, asOfDate = asOf, borrowerIds = target.borrowerIds))
            is EntityResolver.QueryTarget.Single -> resolver.withBorrower(target.interpretation, mutating = false, hi = hi, userText = userText) { Understanding.Query(LedgerQuery.Interest(period, it.borrower.id, asOf)) }
            EntityResolver.QueryTarget.Portfolio -> Understanding.Query(LedgerQuery.Interest(period, borrowerId = null, asOfDate = asOf))
        }
    }

    private suspend fun outstandingQuery(i: Interpretation, userText: String, priorUserText: String, asOf: LocalDate?, hi: Boolean): Understanding {
        val followUp = context.looksLikeFollowUpQuery(userText, priorUserText) || looksLikeSingleBorrowerCorrection(i, userText, priorUserText)
        val resolvedDate = asOf ?: if (followUp) EntityExtractor.resolveTextDate(priorUserText, ledger.today) else null
        return when (val target = resolveQueryScope(i, userText, priorUserText, allowCarryover = followUp)) {
            is EntityResolver.QueryTarget.Multiple -> Understanding.Query(LedgerQuery.Outstanding(null, resolvedDate, borrowerIds = target.borrowerIds))
            is EntityResolver.QueryTarget.Single -> resolver.withBorrower(target.interpretation, mutating = false, hi = hi, userText = userText) { Understanding.Query(LedgerQuery.Outstanding(it.borrower.id, resolvedDate)) }
            EntityResolver.QueryTarget.Portfolio -> Understanding.Query(LedgerQuery.Outstanding(null, resolvedDate))
        }
    }

    private suspend fun resolveQueryScope(i: Interpretation, userText: String, priorUserText: String, allowCarryover: Boolean): EntityResolver.QueryTarget =
        resolver.resolveQueryScope(
            i = i,
            userText = userText,
            priorUserText = priorUserText,
            allowCarryover = allowCarryover,
            hasAllLoans = GrammaticalRoleAnalyzer.hasAllLoansCue(userText),
            stripPortfolioCarryover = context::stripPortfolioCarryover,
        )

    private suspend fun looksLikeSingleBorrowerCorrection(i: Interpretation, userText: String, priorUserText: String): Boolean =
        resolver.looksLikeSingleBorrowerCorrection(
            i = i,
            userText = userText,
            priorUserText = priorUserText,
            blockedByNewOrEdit = GrammaticalRoleAnalyzer.hasNewLoanCue(userText) || GrammaticalRoleAnalyzer.looksLikeEditRequest(userText),
        )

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
        val explicitDate = EntityExtractor.resolveTextDate(userText, ledger.today, priorUserText)
        return when (val target = resolveQueryScope(i, userText, priorUserText, allowCarryover = followUp)) {
            is EntityResolver.QueryTarget.Multiple -> Understanding.Query(LedgerQuery.Outstanding(null, explicitDate ?: asOf, borrowerIds = target.borrowerIds))
            is EntityResolver.QueryTarget.Single -> resolver.withBorrower(target.interpretation, mutating = false, hi = hi, userText = userText) { bs ->
                Understanding.Query(borrowerQueryForText(bs.borrower.id, userText, preferLoans = defaultToLoans))
            }
            EntityResolver.QueryTarget.Portfolio -> if (asOf != null && asOf.isAfter(ledger.today)) {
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
        if (GrammaticalRoleAnalyzer.hasNewLoanCue(userText) || GrammaticalRoleAnalyzer.looksLikeEditRequest(userText)) return null
        val recovered = resolveQueryScope(i, userText, priorUserText, allowCarryover = followUp)
        val explicitDate = EntityExtractor.resolveTextDate(userText, ledger.today, priorUserText)
        if (recovered !is EntityResolver.QueryTarget.Single && recovered !is EntityResolver.QueryTarget.Multiple) return null
        return when {
            GrammaticalRoleAnalyzer.looksLikeInterestQuery(userText) || carriedInterest -> interestSummaryQuery(i, userText, priorUserText, hi)
            explicitDate != null && !GrammaticalRoleAnalyzer.looksLikeLoanDetailsQuery(userText) -> outstandingQuery(i, userText, priorUserText, explicitDate, hi)
            recovered is EntityResolver.QueryTarget.Multiple -> Understanding.Query(LedgerQuery.Outstanding(null, explicitDate, borrowerIds = recovered.borrowerIds))
            recovered is EntityResolver.QueryTarget.Single && (GrammaticalRoleAnalyzer.looksLikeLoanDetailsQuery(userText) || GrammaticalRoleAnalyzer.looksLikeRepaymentHistoryQuery(userText) || GrammaticalRoleAnalyzer.looksLikeBalanceQuery(userText)) ->
                resolver.withBorrower(recovered.interpretation, mutating = false, hi = hi, userText = userText) { bs ->
                    Understanding.Query(
                        when {
                            GrammaticalRoleAnalyzer.looksLikeLoanDetailsQuery(userText) -> LedgerQuery.LoanDetails(bs.borrower.id)
                            GrammaticalRoleAnalyzer.looksLikeRepaymentHistoryQuery(userText) -> LedgerQuery.RepaymentHistory(bs.borrower.id)
                            else -> LedgerQuery.Outstanding(bs.borrower.id, explicitDate)
                        },
                    )
                }
            else -> null
        }
    }

    private fun borrowerQueryForText(borrowerId: String, userText: String, preferLoans: Boolean = false): LedgerQuery = when {
        GrammaticalRoleAnalyzer.looksLikeRepaymentHistoryQuery(userText) -> LedgerQuery.RepaymentHistory(borrowerId)
        GrammaticalRoleAnalyzer.looksLikeLoanDetailsQuery(userText) -> LedgerQuery.LoanDetails(borrowerId)
        GrammaticalRoleAnalyzer.looksLikeBalanceQuery(userText) -> LedgerQuery.Outstanding(borrowerId, null)
        preferLoans -> LedgerQuery.LoanDetails(borrowerId)
        else -> LedgerQuery.BorrowerDetails(borrowerId)
    }

    private fun resolveQueryAsOfDate(i: Interpretation, userText: String, priorUserText: String = ""): LocalDate? {
        EntityExtractor.resolveTextDate(userText, ledger.today, priorUserText)?.let { return it }
        if (userText.isNotBlank()) {
            EntityExtractor.resolveFutureRelativeDurationDate(userText, ledger.today)?.let { return it }
        }
        if ((userText.isNotBlank() || priorUserText.isNotBlank()) &&
            !EntityExtractor.hasExplicitDateOrDurationCue(userText) &&
            !EntityExtractor.hasExplicitDateOrDurationCue(priorUserText)
        ) {
            return null
        }
        i.entities.date?.let { raw -> runCatching { LocalDate.parse(raw) }.getOrNull()?.let { return it } }
        i.entities.month?.let { raw -> runCatching { YearMonth.parse(raw).atEndOfMonth() }.getOrNull()?.let { return it } }
        return null
    }

    private suspend fun addBorrower(i: Interpretation, hi: Boolean): Understanding {
        val name = i.entities.borrowerName ?: return clarifyMissingField(i, "borrower_name", AiStrings.tr(hi, "What is the borrower's name?", "उधारकर्ता का नाम क्या है?"))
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

    private suspend fun createLoanWithContext(
        i: Interpretation,
        userText: String,
        recentTurns: List<String>,
        pendingProposal: ProposedAction?,
        hi: Boolean,
    ): Understanding {
        val merged = context.mergeCreateLoanContext(i, userText, recentTurns)
        return createLoan(merged, userText, pendingProposal, hi)
    }

    private suspend fun createLoan(
        i: Interpretation,
        userText: String,
        pendingProposal: ProposedAction? = null,
        hi: Boolean,
    ): Understanding {
        val e = i.entities
        val resolved = resolver.resolveBorrower(i, mutating = true, allowNew = true, hi = hi)
        if (resolved is EntityResolver.BorrowerResolution.Stop) return resolved.understanding
        val borrowerId: String?; val borrowerName: String; val newName: String?
        val existingSummary: BorrowerSummary?
        when (resolved) {
            is EntityResolver.BorrowerResolution.Existing -> { borrowerId = resolved.summary.borrower.id; borrowerName = resolved.summary.borrower.name; newName = null; existingSummary = resolved.summary }
            is EntityResolver.BorrowerResolution.New -> { borrowerId = null; borrowerName = resolved.name; newName = resolved.name; existingSummary = null }
            is EntityResolver.BorrowerResolution.Stop -> error("unreachable")
        }
        val today = ledger.today
        if (resolved is EntityResolver.BorrowerResolution.Existing && i.resolvedLoanId != IntentValidator.NEW_LOAN && !GrammaticalRoleAnalyzer.hasNewLoanCue(userText)) {
            maybeClarifyNewOrEditLoan(i, resolved.summary, borrowerName, userText, today, hi)?.let { return it }
        }
        if (pendingProposal is CreateLoanAction &&
            NameMatcher.normalize(pendingProposal.borrowerName) == NameMatcher.normalize(borrowerName) &&
            i.resolvedLoanId != IntentValidator.UPDATE_PENDING &&
            i.resolvedLoanId != IntentValidator.NEW_LOAN &&
            userText.isNotBlank() &&
            GrammaticalRoleAnalyzer.looksLikeCreateLoanStatement(userText)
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
                    "$borrowerName के लिए पहले से एक कर्ज़ प्रस्ताव प्रतीक्षा में है (${Money.ofPaise(pendingProposal.principalPaise).formatInr()})। क्या आप इसी प्रस्ताव को अपडेट करना चाहते हैं या एक अलग नया कर्ज़ बनाना चाहते हैं?",
                ),
                listOf(
                    Choice(
                        AiStrings.tr(hi, "Update pending loan proposal", "मौजूदा प्रस्ताव अपडेट करें"),
                        i.copy(intent = IntentType.CREATE_LOAN, entities = updatedEntities, resolvedBorrowerId = borrowerId ?: IntentValidator.NEW_BORROWER, resolvedLoanId = IntentValidator.UPDATE_PENDING),
                    ),
                    Choice(
                        AiStrings.tr(hi, "Create a separate new loan", "अलग नया कर्ज़ बनाएँ"),
                        i.copy(intent = IntentType.CREATE_LOAN, resolvedBorrowerId = borrowerId ?: IntentValidator.NEW_BORROWER, resolvedLoanId = IntentValidator.NEW_LOAN),
                    ),
                ),
            )
        }

        val resolvedBorrowerToken = borrowerId ?: IntentValidator.NEW_BORROWER
        val baseWithBorrower = i.copy(
            intent = IntentType.CREATE_LOAN,
            entities = e.copy(borrowerName = borrowerName),
            resolvedBorrowerId = resolvedBorrowerToken,
        )
        val who = borrowerName
        val principal = e.principalPaise
        if ("principal" in e.invalidFields || principal == null) {
            return clarifyMissingField(baseWithBorrower, "principal", AiStrings.tr(hi, "How much money would you like to lend $who?", "आप $who को कितना पैसा उधार देना चाहते हैं?"))
        }
        if (principal <= 0 || principal > LoanValidator.MAX_PRINCIPAL_PAISE) {
            return Understanding.Reject(AiStrings.tr(hi, "That loan amount isn't valid. Please give an amount greater than zero.", "कर्ज़ की यह राशि मान्य नहीं है। कृपया शून्य से अधिक राशि दर्ज करें।"))
        }
        if ("interest_rate" in e.invalidFields || e.rate == null) {
            return clarifyMissingField(
                baseWithBorrower,
                "interest_rate",
                AiStrings.tr(
                    hi,
                    "What interest rate should I use for $who's loan? You can say 0 for no interest.",
                    "$who के कर्ज़ पर क्या ब्याज दर रखनी है? बिना ब्याज के लिए 0 कह सकते हैं।",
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
            return clarifyMissingField(baseWithBorrower, "custom_period_days", AiStrings.tr(hi, "Every how many days does the ${e.rate}% apply?", "यह ${e.rate}% हर कितने दिनों में लागू होता है?"))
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
            return Understanding.Reject(AiStrings.tr(hi, "The lending date can't be in the future (${DateFormatter.format(lending)}).", "कर्ज़ देने की तारीख भविष्य की नहीं हो सकती (${DateFormatter.format(lending, true)})।"))
        }
        val maturity = e.maturityDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        if (maturity != null && !maturity.isAfter(lending)) {
            return Understanding.Reject(AiStrings.tr(hi, "The due date must be after the lending date (${DateFormatter.format(lending)}).", "अंतिम तिथि कर्ज़ देने की तारीख (${DateFormatter.format(lending, true)}) के बाद की होनी चाहिए।"))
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
            else -> EntityExtractor.parseLoanTypeFromText(userText)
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
                Choice(AiStrings.tr(hi, "Open-ended (no fixed due date)", "अनिश्चित अवधि (कोई तय अंतिम तिथि नहीं)"), readyBase.copy(entities = readyBase.entities.copy(loanType = LoanType.OPEN_ENDED, maturityDate = null))),
                Choice(AiStrings.tr(hi, "Fixed-term — 3 months (${DateFormatter.format(threeM, false)})", "नियत अवधि — 3 महीने (${DateFormatter.format(threeM, true)})"), readyBase.copy(entities = readyBase.entities.copy(loanType = LoanType.FIXED_TERM, maturityDate = threeM.toString()))),
                Choice(AiStrings.tr(hi, "Fixed-term — 6 months (${DateFormatter.format(sixM, false)})", "नियत अवधि — 6 महीने (${DateFormatter.format(sixM, true)})"), readyBase.copy(entities = readyBase.entities.copy(loanType = LoanType.FIXED_TERM, maturityDate = sixM.toString()))),
                Choice(AiStrings.tr(hi, "Fixed-term — 1 year (${DateFormatter.format(oneY, false)})", "नियत अवधि — 1 साल (${DateFormatter.format(oneY, true)})"), readyBase.copy(entities = readyBase.entities.copy(loanType = LoanType.FIXED_TERM, maturityDate = oneY.toString()))),
                Choice(AiStrings.tr(hi, "Fixed-term (another due date)", "नियत अवधि (कोई अन्य तिथि)"), readyBase.copy(entities = readyBase.entities.copy(loanType = LoanType.FIXED_TERM, maturityDate = null))),
            )
            return Understanding.Clarify(
                AiStrings.tr(
                    hi,
                    "Is $who's ${money.formatInr()} loan ($rateDesc) open-ended or a fixed-term loan?",
                    "क्या $who का ${money.formatInr()} का कर्ज़ ($rateDesc) अनिश्चित अवधि का है या नियत अवधि का?",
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
                    "$who का नियत अवधि का कर्ज़ कब तक चुकाना है? नीचे से चुनें या तारीख बताएँ (जैसे \"1 जून 2027\" या \"4 महीने\")।",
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
                AiStrings.tr(hi, "Loan type", "कर्ज़ का प्रकार"),
                if (loanType == LoanType.FIXED_TERM) AiStrings.tr(hi, "Fixed-term", "नियत अवधि") else AiStrings.tr(hi, "Open-ended", "अनिश्चित अवधि"),
            ),
            CardRow(AiStrings.tr(hi, "Lending date", "कर्ज़ देने की तारीख"), DateFormatter.format(lending, hi)),
            CardRow(AiStrings.tr(hi, "Repayment due", "वापसी की अंतिम तिथि"), maturity?.let { DateFormatter.format(it, hi) } ?: AiStrings.tr(hi, "No fixed date", "कोई तय तिथि नहीं")),
        )
        val notes = mutableListOf<String>()
        if (newName != null) {
            notes += AiStrings.tr(
                hi,
                "I couldn't find \"$newName\" in your ledger, so confirming will add them as a new borrower.",
                "आपके बहीखाते में \"$newName\" नाम नहीं मिला, इसलिए पुष्टि करने पर इन्हें नए उधारकर्ता के रूप में जोड़ा जाएगा।",
            )
        }
        val overdueCount = existingSummary?.loans?.count { it.status == LoanStatus.OVERDUE } ?: 0
        if (overdueCount > 0) {
            notes += AiStrings.tr(
                hi,
                "Note: $borrowerName already has $overdueCount overdue loan(s) in your ledger.",
                "ध्यान दें: $borrowerName के खाते में पहले से $overdueCount अतिदेय कर्ज़ हैं।",
            )
        }
        if (loanType == LoanType.FIXED_TERM && maturity != null && !maturity.isAfter(today)) {
            notes += AiStrings.tr(
                hi,
                "Since ${DateFormatter.format(maturity)} is already past or today, this loan will start marked as overdue if unpaid.",
                "चूंकि ${DateFormatter.format(maturity, true)} बीत चुकी है या आज है, बिना भुगतान के यह कर्ज़ तुरंत अतिदेय माना जाएगा।",
            )
        }
        (com.daraza.app.domain.finance.LoanEstimator.estimate(money, lending, loanType, maturity, config) as? DomainResult.Success)?.value?.forEach { p ->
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
            card = ConfirmationCard(AiStrings.tr(hi, "Create this loan?", "यह कर्ज़ बनाएँ?"), rows, notes),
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
        if (samePrincipalAndDate.isEmpty() && !GrammaticalRoleAnalyzer.looksLikeEditRequest(userText)) return null

        val targets = samePrincipalAndDate.ifEmpty { openLoans }
        val newLoanChoice = Choice(
            AiStrings.tr(hi, "Create a new loan", "नया कर्ज़ बनाएँ"),
            i.copy(resolvedBorrowerId = bs.borrower.id, resolvedLoanId = IntentValidator.NEW_LOAN),
        )
        return if (targets.size == 1) {
            val existing = targets[0]
            val question = AiStrings.tr(
                hi,
                "$borrowerName already has an open loan (${existing.loan.principal.formatInr()} lent on ${DateFormatter.format(existing.loan.lendingDate)}). Would you like to edit this existing loan or create a new loan?",
                "$borrowerName का पहले से एक सक्रिय कर्ज़ है (${DateFormatter.format(existing.loan.lendingDate, true)} को ${existing.loan.principal.formatInr()} दिए गए)। क्या आप इसी मौजूदा कर्ज़ को बदलना चाहते हैं या नया कर्ज़ बनाना चाहते हैं?",
            )
            Understanding.Clarify(
                question,
                listOf(Choice(AiStrings.tr(hi, "Edit existing loan", "मौजूदा कर्ज़ बदलें"), editChoiceInterpretation(i, bs, existing)), newLoanChoice),
            )
        } else {
            val question = AiStrings.tr(
                hi,
                "$borrowerName already has ${openLoans.size} open loans. Would you like to edit an existing loan or create a new loan?",
                "$borrowerName के पहले से ${openLoans.size} सक्रिय कर्ज़ हैं। क्या आप किसी मौजूदा कर्ज़ को बदलना चाहते हैं या नया कर्ज़ बनाना चाहते हैं?",
            )
            val editChoices = targets.take(4).map { loan ->
                Choice(
                    AiStrings.tr(
                        hi,
                        "Edit ${loan.loan.principal.formatInr()} loan (${DateFormatter.format(loan.loan.lendingDate)})",
                        "${loan.loan.principal.formatInr()} वाला कर्ज़ बदलें (${DateFormatter.format(loan.loan.lendingDate, true)})",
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

    private fun mergeEditFromUserText(i: Interpretation, userText: String): Interpretation {
        val e = i.entities
        val targetRate = EntityExtractor.extractRateChangeTarget(userText)
        val extractedRate = targetRate ?: EntityExtractor.extractRateFromText(userText)
        val extractedPeriod = extractedRate?.second ?: EntityExtractor.parseRatePeriodOnlyFromText(userText)
        val extractedAmount = if (!EntityExtractor.userTextContainsRateOrDateOnly(userText)) {
            EntityExtractor.extractExplicitRupeesPaise(userText)
        } else {
            null
        }
        val extractedType = EntityExtractor.parseLoanTypeFromText(userText)
        val parsedInterestType = e.interestType ?: EntityExtractor.parseInterestTypeFromText(userText)
        val extractedCompounding = if (parsedInterestType == InterestCalculationType.COMPOUND) {
            EntityExtractor.parseCompoundingFromText(userText)
        } else {
            null
        }
        return i.copy(
            intent = IntentType.EDIT_LOAN,
            entities = e.copy(
                rate = targetRate?.first ?: e.rate ?: extractedRate?.first,
                ratePeriod = targetRate?.second ?: e.ratePeriod ?: extractedPeriod,
                principalPaise = e.principalPaise ?: e.amountPaise ?: extractedAmount,
                loanType = e.loanType ?: extractedType,
                interestType = parsedInterestType,
                compounding = e.compounding ?: extractedCompounding,
            ),
        )
    }

    private suspend fun editLoan(
        i: Interpretation,
        userText: String = "",
        recentTurns: List<String> = emptyList(),
        hi: Boolean = false,
    ): Understanding {
        val explicitTargetRate = if (userText.isNotBlank()) EntityExtractor.extractRateChangeTarget(userText) else null
        val adjustedInput = if (explicitTargetRate != null) {
            i.copy(entities = i.entities.copy(rate = explicitTargetRate.first, ratePeriod = explicitTargetRate.second ?: i.entities.ratePeriod))
        } else {
            i
        }
        val resolvedInput = if (userText.isNotBlank()) context.resolveContextualBorrower(adjustedInput, userText, recentTurns) else adjustedInput
        val e = resolvedInput.entities
        if ("principal" in e.invalidFields || "amount" in e.invalidFields) {
            return Understanding.Reject(AiStrings.tr(hi, "That loan amount isn't valid.", "कर्ज़ की यह राशि मान्य नहीं है।"))
        }
        if ("interest_rate" in e.invalidFields) {
            return Understanding.Reject(AiStrings.tr(hi, "That interest rate isn't valid.", "यह ब्याज दर मान्य नहीं है।"))
        }
        return resolver.withBorrower(resolvedInput, mutating = true, hi = hi, userText = userText) { bs ->
            resolver.chooseLoan(
                resolvedInput,
                bs,
                open = true,
                emptyOpenMessage = AiStrings.tr(hi, "${bs.borrower.name} has no open loans to edit.", "${bs.borrower.name} का संपादन के लिए कोई सक्रिय कर्ज़ नहीं है।"),
                hi = hi,
            ) { summary ->
                val detail = ledger.loanDetail(summary.loan.id)
                    ?: return@chooseLoan Understanding.Reject(AiStrings.tr(hi, "I couldn't load that loan.", "वह कर्ज़ लोड नहीं हो सका।"))
                val loan = detail.loan
                val curCfg = detail.currentConfiguration

                val requestedPrincipal = e.principalPaise ?: e.amountPaise
                if (requestedPrincipal != null && (requestedPrincipal <= 0 || requestedPrincipal > LoanValidator.MAX_PRINCIPAL_PAISE)) {
                    return@chooseLoan Understanding.Reject(AiStrings.tr(hi, "That loan amount isn't valid. Please give an amount greater than zero.", "कर्ज़ की यह राशि मान्य नहीं है। कृपया शून्य से अधिक राशि दें।"))
                }
                val principalChanged = requestedPrincipal != null && requestedPrincipal != loan.principal.amountInPaise
                val targetPrincipal = requestedPrincipal ?: loan.principal.amountInPaise

                val requestedMaturity = if (e.maturityDate != null) {
                    runCatching { LocalDate.parse(e.maturityDate) }.getOrNull()
                        ?: return@chooseLoan Understanding.Reject(AiStrings.tr(hi, "That due date isn't valid.", "यह अंतिम तिथि मान्य नहीं है।"))
                } else {
                    EntityExtractor.extractLoanDueDateFromText(userText, loan.lendingDate, ledger.today)
                }
                val requestedOpenEnded = e.loanType == LoanType.OPEN_ENDED || EntityExtractor.parseLoanTypeFromText(userText) == LoanType.OPEN_ENDED
                val clearMaturityDate = requestedOpenEnded && loan.maturityDate != null && requestedMaturity == null
                val maturityChanged = clearMaturityDate || (requestedMaturity != null && requestedMaturity != loan.maturityDate)
                val targetMaturity = if (clearMaturityDate) null else requestedMaturity ?: loan.maturityDate
                val targetLoanType = if (clearMaturityDate) LoanType.OPEN_ENDED else if (targetMaturity != null) LoanType.FIXED_TERM else loan.loanType
                if (maturityChanged && targetMaturity != null && !targetMaturity.isAfter(loan.lendingDate)) {
                    return@chooseLoan Understanding.Reject(
                        AiStrings.tr(
                            hi,
                            "The due date must be after the lending date (${DateFormatter.format(loan.lendingDate)}).",
                            "अंतिम तिथि कर्ज़ देने की तारीख (${DateFormatter.format(loan.lendingDate, true)}) के बाद की होनी चाहिए।",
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
                            "${bs.borrower.name} के इस कर्ज़ पर पहले से भुगतान या समायोजन दर्ज हैं, इसलिए राशि और अंतिम तिथि नहीं बदली जा सकतीं — केवल आगे की ब्याज दर बदली जा सकती है।",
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
                    else -> return@chooseLoan clarifyMissingField(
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
                                "${bs.borrower.name} के ${loan.principal.formatInr()} वाले कर्ज़ में आप क्या बदलना चाहते हैं — ब्याज दर, राशि या अंतिम तिथि?",
                            ),
                        )
                    } else {
                        val curLabel = AiStrings.rateLabel(curCfg.rate, curCfg.ratePeriod, curCfg.customPeriodDays, hi)
                        Understanding.Reply(
                            AiStrings.tr(
                                hi,
                                "${bs.borrower.name}'s ${loan.principal.formatInr()} loan already uses those terms ($curLabel).",
                                "${bs.borrower.name} के ${loan.principal.formatInr()} वाले कर्ज़ में पहले से यही शर्तें लागू हैं ($curLabel)।",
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
                        AiStrings.tr(hi, "Loan", "कर्ज़"),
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
                        "कर्ज़ की राशि बदलने पर किसी भुगतान से पहले का मूलधन अपडेट हो जाएगा।",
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
                    card = ConfirmationCard(AiStrings.tr(hi, "Edit this loan?", "यह कर्ज़ बदलें?"), rows, notes),
                    clearMaturityDate = clearMaturityDate,
                )
                Understanding.Propose(action)
            }
        }
    }

    private suspend fun recordRepayment(
        i: Interpretation,
        userText: String = "",
        recentTurns: List<String> = emptyList(),
        hi: Boolean = false,
    ): Understanding {
        val borrowerResolved = context.resolveContextualBorrower(i, userText, recentTurns)
        val rawAmount = context.resolveContextualAmountPaise(borrowerResolved, userText, recentTurns, forWhatIf = false)
        val basis = borrowerResolved.entities.interestBasis ?: ContextManager.resolvePrincipalBasis(userText, recentTurns)
        val base = borrowerResolved.copy(
            intent = IntentType.RECORD_REPAYMENT,
            entities = borrowerResolved.entities.copy(amountPaise = rawAmount, principalPaise = null, interestBasis = basis),
        )
        return resolver.withBorrower(base, mutating = true, hi = hi, userText = userText) { bs ->
            val amount = base.entities.amountPaise
            if ("amount" in i.entities.invalidFields || amount == null) {
                val wantsFullPayoff = EntityExtractor.mentionsFullPayoff(userText) || GrammaticalRoleAnalyzer.isCloseLoanRequest(userText)
                if (wantsFullPayoff) {
                    val openLoans = bs.loans.filter { it.isOpen }
                    if (openLoans.size == 1) {
                        val loan = openLoans.single()
                        val full = loan.balance?.totalOutstanding
                        if (full != null && full.isPositive) {
                            return@withBorrower Understanding.Clarify(
                                AiStrings.tr(
                                    hi,
                                    "Confirm settling ${bs.borrower.name}'s loan? The full balance due today (${DateFormatter.format(ledger.today, false)}) is ${full.formatInr()}. Nothing is saved until you confirm.",
                                    "क्या ${bs.borrower.name} का कर्ज़ बंद (चुकता) करना है? आज (${DateFormatter.format(ledger.today, true)}) पूरा बकाया ${full.formatInr()} है। पुष्टि करने तक कुछ सेव नहीं होगा।",
                                ),
                                listOf(
                                    Choice(
                                        AiStrings.tr(hi, "Settle full balance (${full.formatInr()})", "पूरा बकाया चुकता करें (${full.formatInr()})"),
                                        base.copy(
                                            resolvedBorrowerId = bs.borrower.id,
                                            resolvedLoanId = loan.loan.id,
                                            entities = base.entities.copy(amountPaise = full.paise, date = ledger.today.toString()),
                                        ),
                                    ),
                                ),
                            )
                        }
                    }
                }
                return@withBorrower clarifyMissingField(base, "amount", AiStrings.tr(hi, "How much did ${bs.borrower.name} pay?", "${bs.borrower.name} ने कितना भुगतान किया?"))
            }
            if (amount <= 0) {
                return@withBorrower Understanding.Reject(AiStrings.tr(hi, "A repayment must be more than zero.", "भुगतान की राशि शून्य से अधिक होनी चाहिए।"))
            }
            resolver.chooseLoan(base, bs, open = true, hi = hi) { loan ->
                val today = ledger.today
                val hasResolvedChoiceDate = i.intent == IntentType.RECORD_REPAYMENT && i.resolvedLoanId != null && i.entities.date != null
                val repeatCount = if (!hasResolvedChoiceDate && userText.isNotBlank()) EntityExtractor.extractSameDayRepeatCount(userText) else null
                if (repeatCount != null && repeatCount in 2..3) {
                    val singleText = Money.ofPaise(amount).formatInr()
                    val totalPaise = amount * repeatCount
                    val totalText = Money.ofPaise(totalPaise).formatInr()
                    val dateForChoice = EntityExtractor.resolveExplicitPastOrTodayDateFromText(userText, today, recentTurns.firstOrNull().orEmpty()) ?: today
                    return@chooseLoan Understanding.Clarify(
                        AiStrings.tr(
                            hi,
                            "You mentioned $repeatCount separate $singleText payments from ${bs.borrower.name} on the same day. Daraza records one payment at a time to prevent accidental duplicates — how should we record it?",
                            "आपने एक ही दिन में ${bs.borrower.name} से $singleText के $repeatCount अलग भुगतान बताए हैं। गलती से दोहराव रोकने के लिए Daraza एक बार में एक भुगतान दर्ज करता है — इसे कैसे दर्ज करें?",
                        ),
                        listOf(
                            Choice(
                                AiStrings.tr(hi, "Record one $singleText payment first", "पहले एक $singleText भुगतान दर्ज करें"),
                                base.copy(
                                    resolvedBorrowerId = bs.borrower.id,
                                    resolvedLoanId = loan.loan.id,
                                    entities = base.entities.copy(amountPaise = amount, date = dateForChoice.toString()),
                                ),
                            ),
                            Choice(
                                AiStrings.tr(hi, "Record combined $totalText payment", "कुल $totalText एक भुगतान में दर्ज करें"),
                                base.copy(
                                    resolvedBorrowerId = bs.borrower.id,
                                    resolvedLoanId = loan.loan.id,
                                    entities = base.entities.copy(amountPaise = totalPaise, date = dateForChoice.toString()),
                                ),
                            ),
                        ),
                    )
                }
                val unambiguousFutureDate = if (!hasResolvedChoiceDate) {
                    EntityExtractor.resolveUnambiguousFutureDateFromText(userText, today, recentTurns.firstOrNull().orEmpty())
                } else {
                    null
                }
                val vagueMonth = !hasResolvedChoiceDate && unambiguousFutureDate == null && EntityExtractor.hasVagueMonthWithoutDay(userText)
                val date = when {
                    hasResolvedChoiceDate -> runCatching { LocalDate.parse(i.entities.date) }.getOrNull() ?: today
                    unambiguousFutureDate != null -> unambiguousFutureDate
                    vagueMonth -> null
                    else -> EntityExtractor.resolveExplicitPastOrTodayDateFromText(userText, ledger.today, recentTurns.firstOrNull().orEmpty())
                        ?: context.inheritDateFromRepaymentPrompt(userText, recentTurns)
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
                                "${Money.ofPaise(amount).formatInr()} उस कर्ज़ पर ${bs.borrower.name} के कुल बकाया ${Money.ofPaise(err.outstandingInPaise).formatInr()} से अधिक है।",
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
                            val beforePrin = v.outstandingPrincipalBefore.formatInr()
                            val beforeInt = v.outstandingInterestBefore.formatInr()
                            val beforeTotal = (v.outstandingPrincipalBefore + v.outstandingInterestBefore).formatInr()
                            val toInt = v.toInterest.formatInr()
                            val toPrin = v.toPrincipal.formatInr()
                            val remAmt = v.remainingPrincipal.formatInr()
                            val policy = AiStrings.allocationPolicyLabel(v.allocationPolicy, hi)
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
                                    "On ${DateFormatter.format(date)}, total due on ${bs.borrower.name}'s loan is $beforeTotal ($beforePrin principal + $beforeInt accrued interest). Under this loan's $policy rule, $toInt goes to interest and $toPrin reduces ${bs.borrower.name}'s principal from $beforePrin to $remAmt. After this payment, should interest be calculated on the remaining balance or the full original amount?",
                                    "${DateFormatter.format(date, true)} को ${bs.borrower.name} के कर्ज़ पर कुल बकाया $beforeTotal है (मूलधन $beforePrin + अर्जित ब्याज $beforeInt)। इस कर्ज़ के $policy नियम से $toInt ब्याज में जाएगा और $toPrin से ${bs.borrower.name} का मूलधन $beforePrin से घटकर $remAmt हो जाएगा। इसके बाद ब्याज बकाया मूलधन पर लगना चाहिए या पूरी मूल राशि पर?",
                                ),
                                choices,
                            )
                        }

                        val rows = mutableListOf(
                            CardRow(AiStrings.tr(hi, "Borrower", "उधारकर्ता"), bs.borrower.name, true),
                            CardRow(
                                AiStrings.tr(hi, "Loan", "कर्ज़"),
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
                            notes += AiStrings.tr(hi, "This pays the loan off in full.", "इससे यह कर्ज़ पूरी तरह चुकता हो जाएगा।")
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

    private suspend fun simulateRepayment(
        i: Interpretation,
        userText: String,
        recentTurns: List<String>,
        hi: Boolean,
    ): Understanding {
        val borrowerResolved = context.resolveContextualBorrower(i, userText, recentTurns)
        val rawAmount = context.resolveContextualAmountPaise(borrowerResolved, userText, recentTurns, forWhatIf = true)
        val (resolvedDate, projectionDate) = context.resolveWhatIfDates(borrowerResolved, userText, recentTurns)
        val basis = borrowerResolved.entities.interestBasis ?: ContextManager.resolvePrincipalBasis(userText, recentTurns)
        val base = borrowerResolved.copy(
            intent = IntentType.SIMULATE_REPAYMENT,
            entities = borrowerResolved.entities.copy(
                amountPaise = rawAmount,
                principalPaise = null,
                date = resolvedDate?.toString(),
                projectionDate = projectionDate?.toString(),
                interestBasis = basis,
            ),
        )
        if (base.entities.borrowerName == null && base.resolvedBorrowerId == null) {
            return clarifyMissingField(
                base,
                "borrower_name",
                AiStrings.tr(hi, "Who would make this hypothetical repayment?", "यह अनुमानित भुगतान किस उधारकर्ता के लिए देखना है?"),
            )
        }
        return resolver.withBorrower(base, mutating = false, hi = hi, userText = userText) { bs ->
            resolver.chooseLoan(
                base,
                bs,
                open = true,
                emptyOpenMessage = AiStrings.tr(hi, "${bs.borrower.name} has no open loans to simulate a repayment on.", "${bs.borrower.name} का अनुमान देखने के लिए कोई सक्रिय कर्ज़ नहीं है।"),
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
                    val proj = projectionDate?.takeIf { it.isAfter(today) }
                    val choices = mutableListOf(
                        Choice(
                            AiStrings.tr(hi, "Today (${DateFormatter.format(today, false)})", "आज (${DateFormatter.format(today, true)})"),
                            withAmount.copy(entities = withAmount.entities.copy(date = today.toString())),
                        ),
                    )
                    if (proj == null || oneMonth.isBefore(proj)) {
                        choices += Choice(
                            AiStrings.tr(hi, "In 1 month (${DateFormatter.format(oneMonth, false)})", "1 महीने बाद (${DateFormatter.format(oneMonth, true)})"),
                            withAmount.copy(entities = withAmount.entities.copy(date = oneMonth.toString())),
                        )
                    }
                    if (proj == null || endNextMonth.isBefore(proj)) {
                        choices += Choice(
                            AiStrings.tr(hi, "End of next month (${DateFormatter.format(endNextMonth, false)})", "अगले महीने के अंत (${DateFormatter.format(endNextMonth, true)})"),
                            withAmount.copy(entities = withAmount.entities.copy(date = endNextMonth.toString())),
                        )
                    }
                    if (proj != null) {
                        choices += Choice(
                            AiStrings.tr(hi, "On ${DateFormatter.format(proj, false)}", "${DateFormatter.format(proj, true)} को"),
                            withAmount.copy(entities = withAmount.entities.copy(date = proj.toString(), projectionDate = null)),
                        )
                    }
                    loan.loan.maturityDate?.takeIf { it.isAfter(today) && it != oneMonth && it != endNextMonth && it != proj }?.let { due ->
                        choices += Choice(
                            AiStrings.tr(hi, "On due date (${DateFormatter.format(due, false)})", "अंतिम तिथि (${DateFormatter.format(due, true)})"),
                            withAmount.copy(entities = withAmount.entities.copy(date = due.toString())),
                        )
                    }
                    val prompt = if (proj != null) {
                        AiStrings.tr(
                            hi,
                            "If ${bs.borrower.name} returns $amtText, when would the payment be made? I'll project interest up to ${DateFormatter.format(proj, false)} from there. Pick a date below or tell me.",
                            "यदि ${bs.borrower.name} $amtText लौटाते हैं, तो यह भुगतान कब होगा? उसके बाद मैं ${DateFormatter.format(proj, true)} तक का ब्याज दिखाऊँगा। नीचे से तारीख चुनें या लिखें।",
                        )
                    } else {
                        AiStrings.tr(
                            hi,
                            "If ${bs.borrower.name} returns $amtText, when would the payment be made? Pick a date below or tell me (for example, \"15 Feb 2027\" or \"after 2 months\").",
                            "यदि ${bs.borrower.name} $amtText लौटाते हैं, तो यह भुगतान कब होगा? नीचे से चुनें या तारीख बताएँ (जैसे \"15 फ़र॰ 2027\" या \"2 महीने बाद\")।",
                        )
                    }
                    return@chooseLoan Understanding.Clarify(prompt, choices)
                }

                if (resolvedDate.isBefore(loan.loan.lendingDate)) {
                    return@chooseLoan Understanding.Reject(
                        AiStrings.tr(
                            hi,
                            "That loan started on ${DateFormatter.format(loan.loan.lendingDate)}, so the simulated return date can't be before then.",
                            "यह कर्ज़ ${DateFormatter.format(loan.loan.lendingDate, true)} को शुरू हुआ था, इसलिए उससे पहले की तारीख पर भुगतान का अनुमान नहीं निकल सकता।",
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
                        val beforePrin = simPreview.outstandingPrincipalBefore.formatInr()
                        val beforeInt = simPreview.outstandingInterestBefore.formatInr()
                        val beforeTotal = (simPreview.outstandingPrincipalBefore + simPreview.outstandingInterestBefore).formatInr()
                        val toInt = simPreview.toInterest.formatInr()
                        val toPrin = simPreview.toPrincipal.formatInr()
                        val remAmt = simPreview.remainingPrincipal.formatInr()
                        val policy = AiStrings.allocationPolicyLabel(simPreview.allocationPolicy, hi)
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
                                "If ${bs.borrower.name} returns ${Money.ofPaise(rawAmount).formatInr()} on ${DateFormatter.format(resolvedDate)}, total due on that date is $beforeTotal ($beforePrin principal + $beforeInt accrued interest). Under this loan's $policy rule, $toInt covers accrued interest and $toPrin reduces principal from $beforePrin to $remAmt. After that, should future interest be on the remaining balance or the full original amount?",
                                "यदि ${bs.borrower.name} ${DateFormatter.format(resolvedDate, true)} को ${Money.ofPaise(rawAmount).formatInr()} लौटाते हैं, तो उस तारीख तक कुल बकाया $beforeTotal होगा (मूलधन $beforePrin + अर्जित ब्याज $beforeInt)। इस कर्ज़ के $policy नियम से $toInt ब्याज में जाएगा और $toPrin से मूलधन $beforePrin से घटकर $remAmt रह जाएगा। इसके बाद ब्याज बकाया मूलधन पर लगना चाहिए या पूरी मूल राशि पर?",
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
                        projectionDate = projectionDate?.takeIf { it.isAfter(resolvedDate) },
                    ),
                )
            }
        }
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

    private fun handleGeneralOrUnclear(i: Interpretation, userText: String, clarify: Boolean, hi: Boolean): Understanding {
        val raw = if (clarify) i.clarificationQuestion else i.reply
        val echoed = raw != null && GrammaticalRoleAnalyzer.isEchoOfUser(raw, userText)
        if (echoed || clarify || i.intent == IntentType.UNKNOWN_INTENT || raw.isNullOrBlank()) {
            answerLendingConceptIfRelevant(userText, hi)?.let { return Understanding.Reply(it) }
        }
        return if (clarify) {
            val safeQuestion = if (raw == null || echoed) {
                AiStrings.tr(
                    hi,
                    "Could you share a few more details — for example, the borrower's name, amount, and whether it's a loan or repayment?",
                    "कृपया थोड़ा और विवरण दें — जैसे उधारकर्ता का नाम, राशि, और क्या यह नया कर्ज़ है या भुगतान?",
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
                    "मैं आपके उधार के बहीखाते में मदद कर सकता हूँ: उधारकर्ता जोड़ना, कर्ज़ (अनिश्चित अवधि या नियत अवधि) और भुगतान दर्ज करना, और बकाया व ब्याज बताना।",
                )
            } else {
                raw
            }
            Understanding.Reply(safeReply)
        }
    }

    private fun answerLendingConceptIfRelevant(userText: String, hi: Boolean): String? {
        if (userText.isBlank()) return null
        if (ContextManager.isAskingOpenEndedOrFixed(userText)) {
            return AiStrings.tr(
                hi,
                "In Daraza, an Open-ended loan has no fixed due date and continues accruing interest until settled. A Fixed-term loan has a specific repayment due date, after which any unpaid balance is marked overdue.",
                "Daraza में, अनिश्चित अवधि वाले कर्ज़ की कोई तय अंतिम तिथि नहीं होती और चुकता होने तक ब्याज जुड़ता रहता है। नियत अवधि वाले कर्ज़ की एक तय अंतिम तिथि होती है, जिसके बाद बकाया राशि अतिदेय मानी जाती है।",
            )
        }
        if (ContextManager.isAskingSimpleOrCompound(userText)) {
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
}
