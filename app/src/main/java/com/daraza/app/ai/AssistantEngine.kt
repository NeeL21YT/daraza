package com.daraza.app.ai

import com.daraza.app.ai.action.Choice
import com.daraza.app.ai.action.IntentValidator
import com.daraza.app.ai.action.PreExtractedSignals
import com.daraza.app.ai.action.ProposedAction
import com.daraza.app.ai.action.Understanding
import com.daraza.app.ai.intent.EntityExtractor
import com.daraza.app.ai.intent.GrammaticalRoleAnalyzer
import com.daraza.app.ai.intent.IntentParser
import com.daraza.app.ai.intent.IntentType
import com.daraza.app.ai.intent.KeywordIntent
import com.daraza.app.ai.intent.IntentSchema
import com.daraza.app.ai.intent.Interpretation
import com.daraza.app.ai.intent.ParseOutcome
import com.daraza.app.ai.provider.AiChatMessage
import com.daraza.app.ai.provider.AiError
import com.daraza.app.ai.provider.AiLanguages
import com.daraza.app.ai.provider.AiProviderSettings
import com.daraza.app.ai.provider.AiResult
import com.daraza.app.ai.provider.ChatOptions
import com.daraza.app.ai.provider.ChatRole
import com.daraza.app.ai.provider.ChatProvider
import com.daraza.app.ai.provider.ConversationProvider
import com.daraza.app.ai.query.AmountGuard
import com.daraza.app.ai.query.AnswerLine
import com.daraza.app.ai.query.LedgerQueryService
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/** What the assistant produced for one user turn. Exactly one of these reaches the screen. */
sealed interface EngineResult {
    data class Proposal(val action: ProposedAction) : EngineResult
    data class Answer(val text: String, val lines: List<AnswerLine>, val loanId: String?, val reworded: Boolean) : EngineResult
    data class Clarification(val question: String, val choices: List<Choice>) : EngineResult
    data class Reply(val text: String) : EngineResult
    data class Rejected(val text: String) : EngineResult
    /** The AI provider failed. Manual features are unaffected; the user can retry. */
    data class Failed(val error: AiError) : EngineResult
}

/**
 * Orchestrates one conversational turn:
 *   user text -> Gemini (understand) -> IntentParser -> IntentValidator -> [LedgerQueryService | proposal for confirmation] -> Gemini (reword).
 * Gemini never sees or touches the database. It receives only the conversation text and, for the reword step, the minimal facts
 * Daraza computed for THIS question. Nothing in here can write: proposals are executed only by FinancialActionCoordinator.
 */
class AssistantEngine(
    private val provider: ConversationProvider,
    private val validator: IntentValidator,
    private val queries: LedgerQueryService,
    private val settings: AiProviderSettings,
    private val today: () -> LocalDate,
    private val localProvider: ConversationProvider? = null,
) {
    /** [history] ends with the user's latest message. Only the last few turns are sent. */
    suspend fun handle(
        history: List<AiChatMessage>,
        pendingProposal: ProposedAction? = null,
        forceHindi: Boolean? = null,
    ): EngineResult {
        val currentSettings = settings.current()
        val reply = currentSettings.voice.replyLanguage.let { AiLanguages.byCode(it) ?: AiLanguages.default }
        val userTurns = history.takeLast(MAX_CONTEXT_TURNS).filter { it.role == ChatRole.USER }
        val latestHint = userTurns.lastOrNull()?.text.orEmpty()
        val effectivePromptLanguage = if (forceHindi == true || reply.code == "hi-IN") "Hindi" else reply.englishName
        val system = IntentSchema.systemPrompt(today(), effectivePromptLanguage)
        val recent = history.takeLast(MAX_CONTEXT_TURNS)
        val options = ChatOptions(systemInstruction = system, jsonSchema = IntentSchema.schema, maxOutputTokens = 1024)

        val latest = latestHint
        val prior = userTurns.dropLast(1).lastOrNull()?.text.orEmpty()
        val priorConversation = recent.dropLast(1).asReversed().map { it.text }

        // Run deterministic extraction and syntax analysis concurrently with the single LLM inference call.
        val (parsed, preExtracted) = coroutineScope {
            val signalsJob = if (latest.isNotBlank()) {
                async(Dispatchers.Default) {
                    PreExtractedSignals(
                        extracted = EntityExtractor.extractAll(latest, today(), prior),
                        grammar = GrammaticalRoleAnalyzer.analyze(latest),
                    )
                }
            } else {
                null
            }
            var step = interpret(recent, options)
            if (step is Step.Malformed) {
                // One repair attempt: show the model its own invalid output and ask again. Never loops.
                val repair = recent + AiChatMessage(ChatRole.MODEL, step.raw.take(1500)) +
                    AiChatMessage(ChatRole.USER, "That was not valid JSON for the required schema. Reply again with ONLY the JSON object.")
                step = interpret(repair, options)
            }
            step to signalsJob?.await()
        }
        val canFallback = parsed is Step.Malformed ||
            (parsed is Step.Failed && parsed.error == AiError.InvalidResponse)
        if (canFallback) {
            return KeywordIntent.interpret(latest, prior, priorConversation)
                ?.let { resolve(it, latest, prior, priorConversation, pendingProposal, preExtracted = preExtracted, forceHindi = forceHindi) }
                ?: EngineResult.Failed(AiError.InvalidResponse)
        }
        return when (parsed) {
            is Step.Failed -> EngineResult.Failed(parsed.error)
            is Step.Malformed -> EngineResult.Failed(AiError.InvalidResponse)
            is Step.Ok -> {
                var interpretation = parsed.interpretation
                val grammar = preExtracted?.grammar
                if (pendingProposal == null) {
                    val isExplicitTransferOrFuture = grammar != null &&
                        (grammar.isCreateLoanStatement || grammar.isExplicitRepaymentStatement || grammar.isFutureRepaymentPromise)
                    // "Unknown", or a what-if repayment the user's words give no reason to believe in (or clearly a completed repayment / negated no-payment projection):
                    val isNegatedNoPay = grammar?.isNegatedNonPaymentHypothetical == true
                    val isSpeakerBorrowed = grammar?.isSpeakerBorrowedStatement == true
                    val isObligation = grammar?.isOutstandingObligation == true
                    val isRateComparison = grammar?.isHypotheticalRateComparison == true
                    val unsupportedWhatIf = interpretation.intent == IntentType.SIMULATE_REPAYMENT &&
                        (isNegatedNoPay || !KeywordIntent.mentionsWhatIfOrAmount(latest) || (grammar?.isExplicitRepaymentStatement == true && !grammar.isHypotheticalRepayment))
                    // A model turning a plain question into an action (no amount, no action verb in the user's words) is wrong.
                    val unsupportedAction = interpretation.intent.changesData && !KeywordIntent.looksLikeAction(latest) && !isExplicitTransferOrFuture
                    val vague = interpretation.intent == IntentType.GENERAL_QUESTION || interpretation.intent == IntentType.CLARIFICATION_REQUIRED
                    if (!isExplicitTransferOrFuture &&
                        KeywordIntent.isConceptualQuestion(latest) &&
                        (interpretation.intent.isQuery || interpretation.intent == IntentType.UNKNOWN_INTENT || (vague && interpretation.reply.isNullOrBlank()))
                    ) {
                        interpretation = interpretation.copy(intent = IntentType.GENERAL_QUESTION)
                    } else if (isSpeakerBorrowed || isRateComparison) {
                        // Let NluValidator emit the explicit safety rejection / comparison clarification instead of reversing direction or editing.
                        interpretation = interpretation.copy(intent = IntentType.CLARIFICATION_REQUIRED)
                    } else if (isObligation && !isExplicitTransferOrFuture) {
                        interpretation = interpretation.copy(intent = IntentType.GET_OUTSTANDING_BALANCE)
                    } else if (isNegatedNoPay && !isExplicitTransferOrFuture) {
                        val targetIntent = if (grammar.isInterestQuery) IntentType.GET_INTEREST_SUMMARY else IntentType.GET_OUTSTANDING_BALANCE
                        interpretation = interpretation.copy(intent = targetIntent)
                    } else if (grammar?.isCreateLoanStatement == true &&
                        interpretation.intent != IntentType.CREATE_LOAN &&
                        interpretation.intent != IntentType.EDIT_LOAN &&
                        interpretation.intent != IntentType.ADD_BORROWER &&
                        !grammar.isEditRequest
                    ) {
                        interpretation = interpretation.copy(intent = IntentType.CREATE_LOAN)
                    } else if (interpretation.intent == IntentType.UNKNOWN_INTENT || unsupportedWhatIf || unsupportedAction) {
                        when {
                            grammar?.isFutureRepaymentPromise == true -> interpretation = interpretation.copy(intent = IntentType.RECORD_REPAYMENT)
                            grammar?.isExplicitRepaymentStatement == true -> interpretation = interpretation.copy(intent = IntentType.RECORD_REPAYMENT)
                            grammar?.isCreateLoanStatement == true -> interpretation = interpretation.copy(intent = IntentType.CREATE_LOAN)
                            else -> {
                                val replacement = KeywordIntent.interpret(latest, prior, priorConversation)
                                if (replacement != null) {
                                    interpretation = replacement
                                } else if (unsupportedAction && KeywordIntent.looksLikeQuestion(latest)) {
                                    interpretation = Interpretation(IntentType.CLARIFICATION_REQUIRED)
                                }
                            }
                        }
                    } else if ((vague || (settings.current().chatProvider == ChatProvider.LOCAL && interpretation.intent.isQuery)) && !isExplicitTransferOrFuture) {
                        // A small on-device model often answers "general question" or picks a neighbouring intent with full
                        // confidence. When the user's own words clearly name a different read-only question, the words win.
                        // Gemini is trusted over keywords unless it gave up.
                        KeywordIntent.interpret(latest, prior, priorConversation)?.let { k ->
                            if (k.intent != interpretation.intent) {
                                interpretation = k.copy(entities = interpretation.entities.copy(focus = k.entities.focus))
                            }
                        }
                    }
                    // Right intent but a missing detail the words state clearly ("who owes me the most", "how many borrowers").
                    if (interpretation.intent.isQuery && interpretation.entities.focus == null) {
                        KeywordIntent.interpret(latest, prior, priorConversation)?.takeIf { it.intent == interpretation.intent }?.entities?.focus
                            ?.let { f -> interpretation = interpretation.copy(entities = interpretation.entities.copy(focus = f)) }
                    }
                }
                resolve(interpretation, latest, prior, priorConversation, pendingProposal, preExtracted = preExtracted, forceHindi = forceHindi)
            }
        }
    }

    /** Continues after the user picked an option (a borrower or a loan): purely local, no model call for the decision. */
    suspend fun resolve(
        interpretation: Interpretation,
        question: String = "",
        priorQuestion: String = "",
        priorConversation: List<String> = emptyList(),
        pendingProposal: ProposedAction? = null,
        fromChoice: Boolean = false,
        preExtracted: PreExtractedSignals? = null,
        forceHindi: Boolean? = null,
    ): EngineResult =
        when (val u = validator.validate(interpretation, question, priorQuestion, priorConversation, pendingProposal, fromChoice, preExtracted, forceHindi)) {
        is Understanding.Propose -> EngineResult.Proposal(u.action)
        is Understanding.Clarify -> EngineResult.Clarification(u.question, u.choices)
        is Understanding.Reply -> EngineResult.Reply(u.text)
        is Understanding.Reject -> EngineResult.Rejected(u.text)
        is Understanding.Query -> answer(queries.answer(u.query, forceHindi), question, forceHindi)
    }

    private suspend fun answer(a: com.daraza.app.ai.query.QueryAnswer, question: String, forceHindi: Boolean? = null): EngineResult {
        val current = settings.current()
        // Local models stay faster and avoid mislabeling ledger figures when we present Daraza's verified summary directly.
        if (current.chatProvider == ChatProvider.LOCAL) {
            return EngineResult.Answer(a.summary, a.lines, a.loanId, reworded = false)
        }
        val reply = current.voice.replyLanguage.let { AiLanguages.byCode(it) ?: AiLanguages.default }
        val languageName = if (forceHindi == true || reply.code == "hi-IN") "Hindi" else reply.englishName
        val prompt = "User's question: ${question.take(500)}\n\nFACTS (calculated by Daraza):\n${a.facts}"
        val result = (selectedProvider() ?: return EngineResult.Failed(AiError.NotConfigured)).sendMessage(
            listOf(AiChatMessage(ChatRole.USER, prompt)),
            ChatOptions(systemInstruction = IntentSchema.explainPrompt(languageName), maxOutputTokens = 1024),
        )
        val worded = (result as? AiResult.Success)?.value?.text?.trim()
        // The wording is accepted only if it adds no amount of its own; otherwise Daraza's own sentence is shown.
        if (worded != null && worded.isNotEmpty() && AmountGuard.isFaithful(worded, a.allowedPaise)) {
            return EngineResult.Answer(worded, a.lines, a.loanId, reworded = true)
        }
        return EngineResult.Answer(a.summary, a.lines, a.loanId, reworded = false)
    }

    private sealed interface Step {
        data class Ok(val interpretation: Interpretation) : Step
        data class Malformed(val raw: String) : Step
        data class Failed(val error: AiError) : Step
    }

    private suspend fun interpret(messages: List<AiChatMessage>, options: ChatOptions): Step =
        when (val r = (selectedProvider()?.sendMessage(messages, options) ?: AiResult.Failure(AiError.NotConfigured))) {
            is AiResult.Failure -> Step.Failed(r.error)
            is AiResult.Success -> when (val p = IntentParser.parse(r.value.text)) {
                is ParseOutcome.Parsed -> Step.Ok(p.interpretation)
                is ParseOutcome.Malformed -> Step.Malformed(r.value.text)
            }
        }

    private suspend fun selectedProvider(): ConversationProvider? = when (settings.current().chatProvider) {
        ChatProvider.GEMINI -> provider
        ChatProvider.LOCAL -> localProvider
    }

    companion object {
        const val MAX_CONTEXT_TURNS = 8
    }
}
