package com.daraza.app.feature.assistant

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.daraza.app.ai.AiServices
import com.daraza.app.ai.AiStrings
import com.daraza.app.ai.EngineResult
import com.daraza.app.ai.SpeechLanguage
import com.daraza.app.ai.action.ActionCodec
import com.daraza.app.ai.action.ActionStatus
import com.daraza.app.ai.action.AddBorrowerAction
import com.daraza.app.ai.action.CreateLoanAction
import com.daraza.app.ai.action.ExecutionResult
import com.daraza.app.ai.action.NameMatcher
import com.daraza.app.ai.action.ProposedAction
import com.daraza.app.ai.action.RecordRepaymentAction
import com.daraza.app.ai.action.toInterpretation
import com.daraza.app.ai.conversation.ConversationSummary
import com.daraza.app.ai.conversation.MessageKind
import com.daraza.app.ai.conversation.NewMessage
import com.daraza.app.ai.conversation.StoredMessage
import com.daraza.app.ai.intent.Entities
import com.daraza.app.ai.intent.Interpretation
import com.daraza.app.ai.provider.AiChatMessage
import com.daraza.app.ai.provider.AiError
import com.daraza.app.ai.provider.AiLanguages
import com.daraza.app.ai.provider.AiResult
import com.daraza.app.ai.provider.AiSettings
import com.daraza.app.ai.provider.ChatRole
import com.daraza.app.ai.provider.ChatProvider
import com.daraza.app.ai.local.LocalCapabilityIssue
import com.daraza.app.ai.local.LocalInferenceState
import com.daraza.app.ai.local.LocalModelProfile
import com.daraza.app.ai.local.LocalModelRecommendation
import com.daraza.app.ai.provider.ProviderId
import com.daraza.app.ai.provider.ProviderStatus
import com.daraza.app.ai.query.AnswerLine
import com.daraza.app.ai.security.CredentialLoad
import com.daraza.app.ai.speech.RecognitionPreference
import com.daraza.app.ai.speech.SpeechError
import com.daraza.app.ai.speech.SpeechInputEvent
import com.daraza.app.ai.speech.SpeechLanguageChoice
import com.daraza.app.ai.speech.SpeechPhase
import com.daraza.app.ai.speech.SpeechProvider
import com.daraza.app.ai.speech.SpeechRequest
import com.daraza.app.ai.speech.StartResult
import com.daraza.app.ai.voice.SpokenResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** What the assistant is doing right now. The screen always shows one of these, and LISTENING is the ONLY state in which the microphone is open. */
enum class Phase { IDLE, INITIALIZING, LISTENING, PROCESSING_AUDIO, THINKING, WAITING_CONFIRMATION, EXECUTING, SPEAKING, ERROR }

private enum class Busy { THINKING, EXECUTING, SPEAKING }

@Serializable data class LinePayload(val label: String, val value: String)
@Serializable data class AnswerPayload(val lines: List<LinePayload> = emptyList(), val loanId: String? = null, val hindi: Boolean = false)
@Serializable data class ResultPayload(val loanId: String? = null, val borrowerId: String? = null, val hindi: Boolean = false)
@Serializable data class VoiceMeta(val heard: String)
@Serializable data class ChoicePayload(val label: String, val interpretation: Interpretation)

/** A stored message prepared for display: payloads are decoded here, never in the composables. */
data class UiMessage(
    val id: String,
    val kind: MessageKind,
    val text: String,
    val createdAt: Long,
    val status: String? = null,
    val action: ProposedAction? = null,
    val choices: List<String> = emptyList(),
    val lines: List<AnswerLine> = emptyList(),
    val loanId: String? = null,
    val borrowerId: String? = null,
    val error: AiError? = null,
    /** For messages that were spoken: what the recogniser originally heard, when the user changed it before sending. */
    val heard: String? = null,
    val hindi: Boolean? = null,
)

/** A voice-input problem shown to the user, with what they can do about it. [heard] is text that WAS recognised before the problem. */
data class VoiceNotice(val error: SpeechError, val provider: SpeechProvider?, val canRetry: Boolean, val onDeviceAvailable: Boolean = false, val sarvamAvailable: Boolean = false)

/** An informational line about how voice input is being handled (never an error). */
enum class VoiceInfo { USING_DEVICE_SERVICE_NOT_ON_DEVICE, USING_ON_DEVICE_FALLBACK, USING_SARVAM_LANGUAGE, CANCELLED }

data class AssistantUiState(
    val messages: List<UiMessage> = emptyList(),
    val hasOlder: Boolean = false,
    val input: String = "",
    val phase: Phase = Phase.IDLE,
    val recordingMillis: Long = 0,
    val recordingLevel: Float = 0f,
    /** Words recognised so far while listening. Shown live; never sent or acted on. */
    val partialText: String = "",
    val voiceProvider: SpeechProvider? = null,
    val detectedLanguage: String? = null,
    /** The input box holds a transcription the user should check before sending. */
    val checkingTranscript: Boolean = false,
    /** The text exactly as it was recognised. If the user edits the box, this stays available to restore. */
    val heardText: String? = null,
    val voiceInfo: VoiceInfo? = null,
    val chatProvider: ChatProvider = ChatProvider.LOCAL,
    val geminiReady: Boolean = false,
    val localReady: Boolean = false,
    val localModelLoading: Boolean = false,
    val sarvamReady: Boolean = false,
    val recommendedLocalModel: LocalModelProfile? = LocalModelProfile.QWEN_600M,
    val deviceRamGb: Int = 0,
    val localModelSupported: Boolean = true,
    val localUnavailableIssue: LocalCapabilityIssue? = null,
    val voiceInputEnabled: Boolean = true,
    val spokenResponses: Boolean = false,
    val speakingMessageId: String? = null,
    val recordingNotice: VoiceNotice? = null,
    val speechNote: SpeechNote? = null,
    val hasConversation: Boolean = false,
    val lastUserMessage: String? = null,
    val showSpeechLanguageToggle: Boolean = false,
    val activeSpeechScriptTag: String = "en-IN",
    val explicitSpeechScriptTag: String? = null,
    val respondInHindi: Boolean = false,
) {
    val isBusy: Boolean get() = phase in setOf(Phase.INITIALIZING, Phase.LISTENING, Phase.PROCESSING_AUDIO, Phase.THINKING, Phase.EXECUTING)
    val canEditHeard: Boolean get() = heardText != null && input.trim() != heardText.trim()
    val canSend: Boolean get() = input.isNotBlank() && !isBusy
    val assistantReady: Boolean get() = when (chatProvider) {
        ChatProvider.GEMINI -> geminiReady
        ChatProvider.LOCAL -> localReady
    }
}

enum class SpeechNote { NO_VOICE, PROVIDER_FAILED, STOPPED }

sealed interface AssistantEvent {
    data object NeedsSarvamKey : AssistantEvent
    data object MicrophoneUnavailable : AssistantEvent
    data object NeedsMicPermission : AssistantEvent
    data object LooksLikeApiKey : AssistantEvent
}

@OptIn(ExperimentalCoroutinesApi::class)
class AssistantViewModel(private val ai: AiServices) : ViewModel() {

    private data class Local(
        val conversationId: String? = null,
        val limit: Int = PAGE,
        val input: String = "",
        val busy: Busy? = null,
        val checking: Boolean = false,
        val speakingId: String? = null,
        val notice: VoiceNotice? = null,
        val speechNote: SpeechNote? = null,
        val heard: String? = null,
        val info: VoiceInfo? = null,
        val speechScriptOverride: String? = null,
        val speechScriptOverrideForReply: String? = null,
    )

    private data class Capabilities(
        val settings: AiSettings,
        val geminiReady: Boolean,
        val geminiAutoRetryReady: Boolean,
        val localReady: Boolean,
        val localLoading: Boolean,
        val sarvamReady: Boolean,
    ) {
        val activeAutoRetryReady: Boolean
            get() = when (settings.chatProvider) {
                ChatProvider.GEMINI -> geminiAutoRetryReady
                ChatProvider.LOCAL -> localReady
            }
    }

    private data class AutoRetryCandidate(
        val stored: List<StoredMessage>,
        val activeAutoRetryReady: Boolean,
        val visible: Boolean,
        val busy: Busy?,
        val speechPhase: SpeechPhase,
    )

    private val local = MutableStateFlow(Local())
    private val screenVisible = MutableStateFlow(true)
    private val autoRetriedIds = HashSet<String>()
    private val events = Channel<AssistantEvent>(Channel.BUFFERED)
    val eventFlow: Flow<AssistantEvent> = events.receiveAsFlow()
    private var work: Job? = null
    private val json = Json { ignoreUnknownKeys = true }
    @Volatile private var latestReplyLanguage: String = AiLanguages.default.code

    private val storedMessages: Flow<List<StoredMessage>> = local.map { it.conversationId to it.limit }.flatMapLatest { (id, limit) ->
        if (id == null) flowOf(emptyList()) else ai.conversations.observeMessages(id, limit + 1)
    }

    private val localInferenceState = ai.localInferenceEngine?.state ?: flowOf(LocalInferenceState.Uninitialized)
    private val localRecommendation: LocalModelRecommendation? = ai.localInferenceEngine?.recommendation()

    /** Settings, keys, local inference state and the microphone, combined into what the screen needs. */
    private val capabilities = combine(ai.settings.settings, ai.credentials.observePresent(), localInferenceState) { s, present, localState ->
        latestReplyLanguage = s.voice.replyLanguage
        val hasGemini = ProviderId.GEMINI in present
        val geminiInvalid = s.gemini.status == ProviderStatus.KEY_UNRECOVERABLE || s.gemini.status == ProviderStatus.INVALID_KEY
        val geminiAutoRetry = hasGemini && (s.gemini.status == ProviderStatus.CONFIGURED || s.gemini.status == ProviderStatus.CONNECTED)
        val localReady = localState is LocalInferenceState.Ready || localState is LocalInferenceState.Generating
        val localLoading = localState is LocalInferenceState.Loading
        val sarvamReady = ProviderId.SARVAM in present && s.sarvam.status != ProviderStatus.KEY_UNRECOVERABLE
        Capabilities(s, geminiReady = hasGemini && !geminiInvalid, geminiAutoRetryReady = geminiAutoRetry, localReady = localReady, localLoading = localLoading, sarvamReady = sarvamReady)
    }

    val state: StateFlow<AssistantUiState> = combine(local, storedMessages, capabilities, ai.speechInput.state) { l, stored, caps, speech ->
        val settings = caps.settings
        val gemini = caps.geminiReady
        val localReady = caps.localReady
        val localLoading = caps.localLoading
        val sarvam = caps.sarvamReady
        val older = stored.size > l.limit
        val page = if (older) stored.takeLast(l.limit) else stored
        // Hide retried or superseded AI error cards once the user retries or gets a response; keep local confirm-time notes.
        val shown = page.filterIndexed { index, m ->
            m.kind != MessageKind.ERROR ||
                m.status == STATUS_NOTE ||
                (index == page.lastIndex && m.status == null)
        }.map(::toUi)
        val pending = shown.any { it.kind == MessageKind.PROPOSAL && it.status == ActionStatus.PENDING.name }
        val last = shown.lastOrNull()
        val staleSetupError = gemini && last?.kind == MessageKind.ERROR && last.status == null && last.error.isSetupError()
        val phase = when {
            // The microphone phases come straight from the speech input, so the screen can never claim to be listening when it is not.
            speech.phase == SpeechPhase.INITIALIZING -> Phase.INITIALIZING
            speech.phase == SpeechPhase.LISTENING -> Phase.LISTENING
            speech.phase == SpeechPhase.PROCESSING -> Phase.PROCESSING_AUDIO
            l.busy == Busy.THINKING -> Phase.THINKING
            l.busy == Busy.EXECUTING -> Phase.EXECUTING
            l.busy == Busy.SPEAKING -> Phase.SPEAKING
            else -> when {
                pending -> Phase.WAITING_CONFIRMATION
                last?.kind == MessageKind.ERROR && last.status == null && !staleSetupError -> Phase.ERROR
                else -> Phase.IDLE
            }
        }
        val showSpeechToggle = settings.voice.voiceInputEnabled &&
            settings.voice.speechLanguage == SpeechLanguageChoice.HINDI_ENGLISH &&
            settings.voice.recognition != RecognitionPreference.SARVAM
        val explicitScript = explicitSpeechScriptOverride(settings, l.speechScriptOverride, l.speechScriptOverrideForReply)
        val activeSpeechScriptTag = effectiveSpeechScriptTag(
            replyLanguage = settings.voice.replyLanguage,
            overrideTag = l.speechScriptOverride,
            overrideForReply = l.speechScriptOverrideForReply,
        )
        val respondInHindi = explicitScript == "hi-IN" ||
            (explicitScript != "en-IN" && settings.voice.replyLanguage.equals("hi-IN", ignoreCase = true))
        val lastUserMessage = shown.lastOrNull { it.kind == MessageKind.USER }?.text
        AssistantUiState(
            messages = shown, hasOlder = older, input = l.input, phase = phase,
            recordingMillis = speech.elapsedMillis, recordingLevel = speech.level, partialText = speech.partial, voiceProvider = speech.provider,
            detectedLanguage = speech.detectedLanguage, heardText = l.heard, voiceInfo = l.info,
            checkingTranscript = l.checking, chatProvider = settings.chatProvider, geminiReady = gemini, localReady = localReady, localModelLoading = localLoading, sarvamReady = sarvam,
            recommendedLocalModel = if (localRecommendation != null) localRecommendation.recommendedProfile else LocalModelProfile.QWEN_600M,
            deviceRamGb = localRecommendation?.capability?.effectiveRamGb ?: 0,
            localModelSupported = localRecommendation?.supportsLocalInference ?: true,
            localUnavailableIssue = localRecommendation?.issue,
            voiceInputEnabled = settings.voice.voiceInputEnabled,
            spokenResponses = settings.voice.spokenResponses, speakingMessageId = l.speakingId, recordingNotice = l.notice, speechNote = l.speechNote,
            hasConversation = l.conversationId != null,
            lastUserMessage = lastUserMessage,
            showSpeechLanguageToggle = showSpeechToggle,
            activeSpeechScriptTag = activeSpeechScriptTag,
            explicitSpeechScriptTag = explicitScript,
            respondInHindi = respondInHindi,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AssistantUiState())

    val conversations: StateFlow<List<ConversationSummary>> = ai.conversations.observeConversations(HISTORY_LIMIT)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch { ai.conversations.latestConversationId()?.let { id -> local.update { it.copy(conversationId = id) } } }
        // If the selected chat provider becomes usable while a conversation ends on a setup error, immediately pick up the waiting message.
        viewModelScope.launch {
            combine(storedMessages, capabilities, screenVisible, local.map { it.busy }, ai.speechInput.state) { stored, caps, visible, busy, speech ->
                AutoRetryCandidate(stored, caps.activeAutoRetryReady, visible, busy, speech.phase)
            }.collect { c ->
                if (!c.visible || !c.activeAutoRetryReady || c.busy != null || c.speechPhase != SpeechPhase.IDLE) return@collect
                val last = c.stored.lastOrNull() ?: return@collect
                if (last.kind != MessageKind.ERROR || last.status != null || last.payload !in SETUP_ERROR_NAMES) return@collect
                if (c.stored.none { it.kind == MessageKind.USER }) return@collect
                if (!autoRetriedIds.add(last.id)) return@collect
                retryResolvedSetupError(last.conversationId, last.id)
            }
        }
        // Speech results arrive here. Text only ever goes into the box for the user to check: nothing is sent or executed from here.
        viewModelScope.launch {
            ai.speechInput.events.collect { e ->
                when (e) {
                    is SpeechInputEvent.Final -> {
                        val chosen = pickExactBorrowerAlternative(e.text, e.alternatives)
                        local.update {
                            val merged = (it.input.trim() + " " + chosen).trim().take(MAX_INPUT)
                            it.copy(input = merged, checking = true, heard = (if (it.input.isBlank()) chosen else merged), notice = null)
                        }
                    }
                    is SpeechInputEvent.Failed -> viewModelScope.launch {
                        val caps = ai.speechInput.capabilities()
                        local.update {
                            var next = it.copy(notice = VoiceNotice(e.error, e.provider, e.canRetry, caps.onDeviceAvailable, caps.sarvamConfigured))
                            if (e.heardSoFar.isNotBlank()) { // never discard what was heard
                                val merged = (it.input.trim() + " " + e.heardSoFar).trim().take(MAX_INPUT)
                                next = next.copy(input = merged, checking = true, heard = merged)
                            }
                            next
                        }
                    }
                    SpeechInputEvent.Cancelled -> local.update { it.copy(info = VoiceInfo.CANCELLED) }
                    is SpeechInputEvent.ProviderNote -> local.update {
                        it.copy(info = when (e.reason) {
                            SpeechInputEvent.ProviderNote.Reason.ON_DEVICE_NOT_AVAILABLE -> VoiceInfo.USING_DEVICE_SERVICE_NOT_ON_DEVICE
                            SpeechInputEvent.ProviderNote.Reason.DEVICE_SERVICE_NOT_AVAILABLE -> VoiceInfo.USING_ON_DEVICE_FALLBACK
                            SpeechInputEvent.ProviderNote.Reason.LANGUAGE_NOT_SUPPORTED_NATIVELY -> VoiceInfo.USING_SARVAM_LANGUAGE
                        })
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ typing and sending

    fun onInputChange(text: String) = local.update { it.copy(input = text.take(MAX_INPUT), checking = if (text.isEmpty()) false else it.checking, heard = if (text.isEmpty()) null else it.heard) }
    /** Puts the text back exactly as the recogniser produced it, undoing the user's edits. */
    fun useHeardText() = local.update { l -> l.heard?.let { l.copy(input = it) } ?: l }
    fun copyPreviousToInput() {
        val prev = state.value.lastUserMessage?.trim().takeIf { !it.isNullOrEmpty() } ?: return
        local.update { it.copy(input = prev.take(MAX_INPUT), checking = false, heard = null, notice = null) }
    }
    fun dismissVoiceInfo() = local.update { it.copy(info = null) }
    fun dismissTranscriptHint() = local.update { it.copy(checking = false) }
    fun dismissRecordingNotice() { ai.speechInput.discardPending(); local.update { it.copy(notice = null) } }
    fun dismissSpeechNote() = local.update { it.copy(speechNote = null) }
    fun selectSpeechScript(tag: String) {
        if (tag != "en-IN" && tag != "hi-IN") return
        local.update { it.copy(speechScriptOverride = tag, speechScriptOverrideForReply = latestReplyLanguage) }
    }
    fun loadOlder() = local.update { it.copy(limit = it.limit + PAGE) }

    fun onSend() = send(local.value.input)
    fun onPromptSelected(text: String) = send(text)

    private fun send(raw: String) {
        val text = raw.trim()
        if (text.isEmpty() || local.value.busy != null && local.value.busy != Busy.SPEAKING) return
        if (LooksLikeKey.matches(text)) {
            // Never send or store a pasted secret.
            local.update { it.copy(input = "", checking = false, heard = null) }
            events.trySend(AssistantEvent.LooksLikeApiKey)
            return
        }
        stopSpeaking()
        work?.cancel()
        work = viewModelScope.launch {
            val conv = ensureConversation()
            val heard = local.value.heard
            local.update { it.copy(input = "", checking = false, notice = null, speechNote = null, heard = null, info = null) }
            // A message that began as speech keeps what the recogniser originally heard, so edits never erase the original.
            ai.conversations.append(conv, NewMessage(MessageKind.USER, text, payload = heard?.let { h -> json.encodeToString(VoiceMeta.serializer(), VoiceMeta(heard = h)) }))
            when (ai.settings.current().chatProvider) {
                ChatProvider.GEMINI -> when (ai.credentials.load(ProviderId.GEMINI)) {
                    is CredentialLoad.Present -> runEngine(conv)
                    CredentialLoad.Missing -> ai.conversations.append(conv, NewMessage(MessageKind.ERROR, "", payload = AiError.NotConfigured::class.simpleName))
                    CredentialLoad.Unrecoverable -> {
                        ai.noteFailure(ProviderId.GEMINI, AiError.KeyUnrecoverable)
                        ai.conversations.append(conv, NewMessage(MessageKind.ERROR, "", payload = AiError.KeyUnrecoverable::class.simpleName))
                    }
                }
                ChatProvider.LOCAL -> if (ensureLocalReady()) runEngine(conv)
                else ai.conversations.append(conv, NewMessage(MessageKind.ERROR, "", payload = AiError.NotConfigured::class.simpleName))
            }
        }
    }

    private suspend fun ensureLocalReady(): Boolean {
        val engine = ai.localInferenceEngine ?: return false
        val current = engine.state.value
        if (current is LocalInferenceState.Ready || current is LocalInferenceState.Generating) return true
        val manager = ai.localModelManager
        if (manager != null) {
            engine.restoreSavedModel(manager, ai.settings)
        }
        val after = engine.state.value
        return after is LocalInferenceState.Ready || after is LocalInferenceState.Generating
    }

    /** Re-asks the last question after an AI failure. Never touches the ledger. */
    fun retry(errorMessageId: String) {
        if (local.value.busy != null) return
        val conv = local.value.conversationId ?: return
        work?.cancel()
        work = viewModelScope.launch {
            val msg = ai.conversations.message(errorMessageId)
            if (msg?.payload in SETUP_ERROR_NAMES) {
                when (ai.settings.current().chatProvider) {
                    ChatProvider.GEMINI -> when (ai.credentials.load(ProviderId.GEMINI)) {
                        is CredentialLoad.Present -> ai.conversations.deleteMessage(errorMessageId)
                        CredentialLoad.Missing -> {
                            ai.conversations.updateMessage(errorMessageId, null, AiError.NotConfigured::class.simpleName)
                            return@launch
                        }
                        CredentialLoad.Unrecoverable -> {
                            ai.noteFailure(ProviderId.GEMINI, AiError.KeyUnrecoverable)
                            ai.conversations.updateMessage(errorMessageId, null, AiError.KeyUnrecoverable::class.simpleName)
                            return@launch
                        }
                    }
                    ChatProvider.LOCAL -> if (ensureLocalReady()) ai.conversations.deleteMessage(errorMessageId)
                    else {
                        ai.conversations.updateMessage(errorMessageId, null, AiError.NotConfigured::class.simpleName)
                        return@launch
                    }
                }
            } else {
                ai.conversations.deleteMessage(errorMessageId)
            }
            runEngine(conv)
        }
    }

    fun switchToGemini() {
        viewModelScope.launch {
            ai.settings.setChatProvider(ChatProvider.GEMINI)
        }
    }

    private fun retryResolvedSetupError(conv: String, errorMessageId: String) {
        work?.cancel()
        work = viewModelScope.launch {
            when (ai.settings.current().chatProvider) {
                ChatProvider.GEMINI -> when (ai.credentials.load(ProviderId.GEMINI)) {
                    is CredentialLoad.Present -> {
                        ai.conversations.deleteMessage(errorMessageId)
                        runEngine(conv)
                    }
                    CredentialLoad.Unrecoverable -> {
                        ai.noteFailure(ProviderId.GEMINI, AiError.KeyUnrecoverable)
                        ai.conversations.updateMessage(errorMessageId, null, AiError.KeyUnrecoverable::class.simpleName)
                    }
                    CredentialLoad.Missing -> Unit
                }
                ChatProvider.LOCAL -> if (ensureLocalReady()) {
                    ai.conversations.deleteMessage(errorMessageId)
                    runEngine(conv)
                }
            }
        }
    }

    fun cancelThinking() { if (local.value.busy == Busy.THINKING) { work?.cancel(); local.update { it.copy(busy = null) } } }

    private fun explicitSpeechScriptOverride(
        settings: AiSettings,
        overrideTag: String?,
        overrideForReply: String?,
    ): String? {
        val showSpeechToggle = settings.voice.voiceInputEnabled &&
            settings.voice.speechLanguage == SpeechLanguageChoice.HINDI_ENGLISH &&
            settings.voice.recognition != RecognitionPreference.SARVAM
        return if (showSpeechToggle && overrideTag != null && overrideForReply == settings.voice.replyLanguage) {
            overrideTag
        } else {
            null
        }
    }

    private suspend fun resolveHindiForTurn(
        textHint: String = "",
        messages: List<StoredMessage> = emptyList(),
        extraHint: String = "",
    ): Boolean {
        if (ai.isHindi()) return true
        val s = ai.settings.current()
        when (explicitSpeechScriptOverride(s, local.value.speechScriptOverride, local.value.speechScriptOverrideForReply)) {
            "en-IN" -> return false
            "hi-IN" -> return true
        }
        if (s.voice.replyLanguage.equals("hi-IN", ignoreCase = true)) return true
        if (AiStrings.containsDevanagari(textHint) || AiStrings.containsDevanagari(extraHint)) return true
        if (messages.isEmpty()) return false
        val prevNonUser = messages.dropLastWhile { it.kind == MessageKind.USER }.lastOrNull() ?: return false
        if (!AiStrings.containsDevanagari(prevNonUser.text)) return false
        if (textHint.isBlank()) return true
        // Keep Hindi when the user follows up with a brief Latin/numeric clarification (e.g. "2", "monthly")
        // right after an open Hindi question, choice prompt, or pending Hindi proposal.
        val isOpenHindiPrompt = prevNonUser.kind == MessageKind.CHOICES ||
            (prevNonUser.kind == MessageKind.PROPOSAL && prevNonUser.status == ActionStatus.PENDING.name) ||
            (prevNonUser.kind == MessageKind.ASSISTANT && prevNonUser.text.contains('?'))
        val wordCount = textHint.trim().split(Regex("\\s+")).size
        return isOpenHindiPrompt && wordCount <= 4
    }

    private suspend fun runEngine(conv: String) {
        val myJob = currentCoroutineContext()[Job]
        local.update { it.copy(busy = Busy.THINKING) }
        try {
            val rawRecent = ai.conversations.recentMessages(conv, CONTEXT_MESSAGES)
            val history = rawRecent.mapNotNull(::toChat)
            val pendingProposal = latestPendingProposal(rawRecent)
            val latestUser = rawRecent.lastOrNull { it.kind == MessageKind.USER }?.text.orEmpty()
            val forceHi = resolveHindiForTurn(latestUser, rawRecent)
            val result = ai.engine.handle(history, pendingProposal, forceHindi = forceHi)
            withContext(NonCancellable) {
                clearThinkingIfCurrent(myJob)
                handle(conv, result, forceHi)
            }
        } finally {
            if (work == null || work === myJob || work?.isActive != true) finishTurn()
        }
    }

    private fun clearThinkingIfCurrent(myJob: Job?) {
        if ((work == null || work === myJob) && local.value.busy == Busy.THINKING) {
            local.update { if (it.busy == Busy.THINKING) it.copy(busy = null) else it }
        }
    }

    private suspend fun handle(conv: String, r: EngineResult, forceHi: Boolean = false) {
        if (r !is EngineResult.Failed) {
            ai.conversations.recentMessages(conv, 4)
                .filter { it.kind == MessageKind.ERROR && it.status != STATUS_NOTE }
                .forEach { ai.conversations.deleteMessage(it.id) }
        }
        when (r) {
            is EngineResult.Proposal -> {
                ai.conversations.recentMessages(conv, CONTEXT_MESSAGES)
                    .filter { it.kind == MessageKind.PROPOSAL && it.status == ActionStatus.PENDING.name }
                    .forEach { ai.conversations.updateMessage(it.id, ActionStatus.SUPERSEDED.name) }
                ai.conversations.append(conv, NewMessage(MessageKind.PROPOSAL, r.action.card.title, ActionCodec.encode(r.action), ActionStatus.PENDING.name))
            }
            is EngineResult.Answer -> {
                val m = ai.conversations.append(conv, NewMessage(MessageKind.ANSWER, r.text, json.encodeToString(AnswerPayload.serializer(), AnswerPayload(r.lines.map { LinePayload(it.label, it.value) }, r.loanId, hindi = forceHi))))
                autoSpeak(m.id, r.text)
            }
            is EngineResult.Clarification ->
                if (r.choices.isEmpty()) ai.conversations.append(conv, NewMessage(MessageKind.ASSISTANT, r.question))
                else ai.conversations.append(conv, NewMessage(MessageKind.CHOICES, r.question, json.encodeToString(ListSerializer(ChoicePayload.serializer()), r.choices.map { ChoicePayload(it.label, it.interpretation) }), STATUS_OPEN))
            is EngineResult.Reply -> autoSpeak(ai.conversations.append(conv, NewMessage(MessageKind.ASSISTANT, r.text)).id, r.text)
            is EngineResult.Rejected -> autoSpeak(ai.conversations.append(conv, NewMessage(MessageKind.ASSISTANT, r.text)).id, r.text)
            is EngineResult.Failed -> {
                if (ai.settings.current().chatProvider == ChatProvider.GEMINI) {
                    ai.noteFailure(ProviderId.GEMINI, r.error)
                }
                ai.conversations.append(conv, NewMessage(MessageKind.ERROR, errorKey(r.error), payload = r.error::class.simpleName))
            }
        }
    }

    // ------------------------------------------------------------------ choices and confirmations

    fun onChoice(messageId: String, index: Int) {
        if (local.value.busy != null) return
        val conv = local.value.conversationId ?: return
        work?.cancel()
        work = viewModelScope.launch {
            val myJob = currentCoroutineContext()[Job]
            val msg = ai.conversations.message(messageId) ?: return@launch
            if (msg.status != STATUS_OPEN) return@launch
            val choice = decodeChoices(msg).getOrNull(index) ?: return@launch
            ai.conversations.updateMessage(messageId, "$STATUS_CHOSE${choice.label}")
            local.update { it.copy(busy = Busy.THINKING) }
            try {
                val recentRaw = ai.conversations.recentMessages(conv, CONTEXT_MESSAGES)
                val userMsgs = recentRaw.filter { it.kind == MessageKind.USER }
                val lastQuestion = userMsgs.lastOrNull()?.text.orEmpty()
                val priorQuestion = userMsgs.dropLast(1).lastOrNull()?.text.orEmpty()
                val priorConversation = recentRaw.asReversed().map { it.text }
                val pendingProposal = latestPendingProposal(recentRaw)
                val forceHi = resolveHindiForTurn(lastQuestion, recentRaw, "${msg.text} ${choice.label}")
                val result = ai.engine.resolve(choice.interpretation, lastQuestion, priorQuestion, priorConversation, pendingProposal, fromChoice = true, forceHindi = forceHi)
                withContext(NonCancellable) {
                    clearThinkingIfCurrent(myJob)
                    handle(conv, result, forceHi)
                }
            } finally {
                if (work == null || work === myJob || work?.isActive != true) finishTurn()
            }
        }
    }

    /** The ONLY path from a proposal to the ledger: the user's tap on Confirm. */
    fun onConfirm(messageId: String) {
        if (local.value.busy != null) return
        val conv = local.value.conversationId ?: return
        viewModelScope.launch {
            val msg = ai.conversations.message(messageId) ?: return@launch
            if (msg.status != ActionStatus.PENDING.name) return@launch
            val action = msg.payload?.let(ActionCodec::decode) ?: return@launch
            local.update { it.copy(busy = Busy.EXECUTING) }
            val forceHi = resolveHindiForTurn("", emptyList(), action.card.title)
            // Run to completion even if the user leaves the screen: the repositories make each change atomic, and the proposal id makes a repeat harmless.
            val result = withContext(NonCancellable) { ai.coordinator.confirm(action, forceHindi = forceHi) }
            when (result) {
                is ExecutionResult.Failed -> {
                    val nothingSaved = AiStrings.tr(forceHi, NOTHING_SAVED, NOTHING_SAVED_HI)
                    ai.conversations.append(conv, NewMessage(MessageKind.ERROR, "${result.message}\n\n$nothingSaved", status = STATUS_NOTE, payload = "Failed"))
                }
                ExecutionResult.InProgress -> Unit
                else -> {
                    ai.conversations.updateMessage(messageId, ActionStatus.EXECUTED.name)
                    val payload = when (result) {
                        is ExecutionResult.LoanCreated -> ResultPayload(loanId = result.loanId, hindi = forceHi)
                        is ExecutionResult.LoanUpdated -> ResultPayload(loanId = result.loanId, hindi = forceHi)
                        is ExecutionResult.RepaymentRecorded -> ResultPayload(loanId = result.loanId, hindi = forceHi)
                        is ExecutionResult.BorrowerAdded -> ResultPayload(borrowerId = result.borrowerId, hindi = forceHi)
                    }
                    val m = ai.conversations.append(conv, NewMessage(MessageKind.RESULT, result.message, json.encodeToString(ResultPayload.serializer(), payload)))
                    autoSpeak(m.id, result.message)
                }
            }
            finishTurn()
        }
    }

    fun onCancelAction(messageId: String) {
        val conv = local.value.conversationId ?: return
        viewModelScope.launch {
            val msg = ai.conversations.message(messageId) ?: return@launch
            if (msg.status != ActionStatus.PENDING.name) return@launch
            ai.conversations.updateMessage(messageId, ActionStatus.CANCELLED.name)
            val forceHi = resolveHindiForTurn("", emptyList(), msg.text)
            ai.conversations.append(conv, NewMessage(MessageKind.ASSISTANT, AiStrings.tr(forceHi, CANCELLED_TEXT, CANCELLED_TEXT_HI)))
        }
    }

    /** Re-validates an edited proposal from scratch (every rule runs again) and replaces the old card only if the new one is valid. */
    fun onEdit(messageId: String, change: (Entities) -> Entities) {
        if (local.value.busy != null) return
        val conv = local.value.conversationId ?: return
        viewModelScope.launch {
            val msg = ai.conversations.message(messageId) ?: return@launch
            if (msg.status != ActionStatus.PENDING.name) return@launch
            val action = msg.payload?.let(ActionCodec::decode) ?: return@launch
            val base = action.toInterpretation()
            val edited = change(base.entities)
            val borrowerChanged = action is CreateLoanAction &&
                !edited.borrowerName.isNullOrBlank() &&
                com.daraza.app.ai.action.NameMatcher.normalize(edited.borrowerName) != com.daraza.app.ai.action.NameMatcher.normalize(action.borrowerName)
            local.update { it.copy(busy = Busy.THINKING) }
            try {
                val forceHi = resolveHindiForTurn("", emptyList(), action.card.title)
                val r = ai.engine.resolve(
                    base.copy(
                        entities = edited,
                        resolvedBorrowerId = if (borrowerChanged) null else base.resolvedBorrowerId,
                    ),
                    forceHindi = forceHi,
                )
                withContext(NonCancellable) {
                    if (local.value.busy == Busy.THINKING) local.update { it.copy(busy = null) }
                    when (r) {
                        is EngineResult.Proposal -> {
                            ai.conversations.updateMessage(messageId, ActionStatus.SUPERSEDED.name)
                            ai.conversations.append(conv, NewMessage(MessageKind.PROPOSAL, r.action.card.title, ActionCodec.encode(r.action), ActionStatus.PENDING.name))
                        }
                        else -> handle(conv, r, forceHi) // the edit was not valid: explain why; the original proposal stays pending
                    }
                }
            } finally { finishTurn() }
        }
    }

    // ------------------------------------------------------------------ voice input

    /** [override] lets the user retry once with a different engine from an error message (for example "try on-device"). */
    fun startVoice(override: RecognitionPreference? = null) {
        if (local.value.busy != null && local.value.busy != Busy.SPEAKING) return
        if (state.value.phase in setOf(Phase.INITIALIZING, Phase.LISTENING, Phase.PROCESSING_AUDIO)) return
        viewModelScope.launch {
            stopSpeaking()
            local.update { it.copy(notice = null, speechNote = null, info = null) }
            when (val r = ai.speechInput.start(request(override))) {
                StartResult.Started -> Unit
                StartResult.NeedsPermission -> events.trySend(AssistantEvent.NeedsMicPermission)
                is StartResult.Unavailable -> {
                    if (r.error == SpeechError.SarvamNotConfigured) { events.trySend(AssistantEvent.NeedsSarvamKey); return@launch }
                    val caps = ai.speechInput.capabilities()
                    local.update { it.copy(notice = VoiceNotice(r.error, null, canRetry = false, onDeviceAvailable = caps.onDeviceAvailable, sarvamAvailable = caps.sarvamConfigured)) }
                }
            }
        }
    }

    private suspend fun request(override: RecognitionPreference? = null): SpeechRequest {
        val v = ai.settings.current().voice
        latestReplyLanguage = v.replyLanguage
        val l = local.value
        val preferredScriptTag = if (v.speechLanguage == SpeechLanguageChoice.HINDI_ENGLISH) {
            effectiveSpeechScriptTag(v.replyLanguage, l.speechScriptOverride, l.speechScriptOverrideForReply)
        } else {
            null
        }
        val hints = runCatching {
            ai.ledger.activeBorrowerNames()
                .asSequence()
                .flatMap { name ->
                    val full = name.trim()
                    val first = full.substringBefore(' ').trim()
                    sequenceOf(full, first).filter { it.length >= 2 }
                }
                .distinct()
                .take(60)
                .toList()
        }.getOrDefault(emptyList())
        return SpeechRequest(v.speechLanguage, override ?: v.recognition, v.allowSarvamFallback, v.replyLanguage, hints, preferredScriptTag)
    }

    private fun effectiveSpeechScriptTag(
        replyLanguage: String,
        overrideTag: String?,
        overrideForReply: String?,
    ): String = if (overrideTag != null && overrideForReply == replyLanguage) {
        overrideTag
    } else if (replyLanguage == "hi-IN") {
        "hi-IN"
    } else {
        "en-IN"
    }

    /**
     * When Android returns multiple N-best speech hypotheses (e.g. ["Lakshmi ...", "Laxmi ..."]), prefer one that
     * matches an active borrower's exact spelling while remaining phonetically equivalent to what was heard.
     */
    private suspend fun pickExactBorrowerAlternative(primary: String, alternatives: List<String>): String {
        if (alternatives.isEmpty() || primary.isBlank()) return primary
        val activeNames = runCatching { ai.ledger.activeBorrowerNames() }.getOrDefault(emptyList())
        return NameMatcher.pickSpeechAlternative(primary, alternatives, activeNames)
    }

    /** Ends the user's turn: the recognizer delivers its final text into the input box. */
    fun stopVoice() = ai.speechInput.stop()

    fun cancelVoice() = ai.speechInput.cancel()

    /** Tries again after a temporary failure. A held Sarvam recording is re-sent; a native session is simply started again. */
    fun retryVoice() {
        val n = local.value.notice ?: return
        viewModelScope.launch {
            local.update { it.copy(notice = null) }
            if (n.provider == SpeechProvider.SARVAM && n.canRetry) ai.speechInput.retry(request()) else startVoice()
        }
    }

    // ------------------------------------------------------------------ speaking

    /** Remembers what to read aloud; it is spoken by [finishTurn] once the assistant is no longer busy, never in the middle of a turn. */
    private suspend fun autoSpeak(messageId: String, text: String) {
        if (ai.settings.current().voice.spokenResponses) speakAfter = messageId to text
    }

    @Volatile private var speakAfter: Pair<String, String>? = null

    private fun finishTurn() {
        local.update { if (it.busy == Busy.THINKING || it.busy == Busy.EXECUTING) it.copy(busy = null) else it }
        speakAfter?.let { (id, text) -> speakAfter = null; speak(id, text) }
    }

    private var speakJob: Job? = null
    private var speakToken: Long = 0L

    fun toggleSpeak(messageId: String, text: String) {
        if (local.value.speakingId == messageId) stopSpeaking() else speak(messageId, text)
    }

    private fun speak(messageId: String, text: String) {
        if (local.value.busy != null && local.value.busy != Busy.SPEAKING) return
        val token = ++speakToken
        speakJob?.cancel()
        ai.speech.stop()
        speakJob = viewModelScope.launch {
            local.update { it.copy(busy = Busy.SPEAKING, speakingId = messageId, speechNote = null) }
            try {
                val preferred = ai.settings.current().voice.replyLanguage
                val result = ai.speech.speak(text, SpeechLanguage.forText(text, preferred))
                withContext(NonCancellable) {
                    if (token != speakToken) return@withContext
                    local.update {
                        if (it.speakingId != messageId) it // another message took over
                        else it.copy(
                            busy = if (it.busy == Busy.SPEAKING) null else it.busy, speakingId = null,
                            speechNote = when (result) {
                                is SpokenResult.TextOnly -> if (result.sarvamError != null) SpeechNote.PROVIDER_FAILED else SpeechNote.NO_VOICE
                                SpokenResult.Stopped, SpokenResult.SarvamVoice, SpokenResult.DeviceVoice -> null
                            },
                        )
                    }
                }
            } catch (_: kotlinx.coroutines.CancellationException) {
                withContext(NonCancellable) {
                    if (token == speakToken) {
                        local.update { if (it.busy == Busy.SPEAKING) it.copy(busy = null, speakingId = null) else it.copy(speakingId = null) }
                    }
                }
            }
        }
    }

    fun stopSpeaking() {
        speakToken++
        speakJob?.cancel()
        speakJob = null
        ai.speech.stop()
        local.update { if (it.busy == Busy.SPEAKING) it.copy(busy = null, speakingId = null, speechNote = null) else it.copy(speakingId = null) }
    }

    // ------------------------------------------------------------------ conversations

    fun newConversation() {
        stopSpeaking(); ai.speechInput.cancel(); work?.cancel(); ai.speechInput.discardPending()
        local.update { Local(limit = PAGE) }
    }

    fun openConversation(id: String) {
        stopSpeaking(); work?.cancel()
        local.update { Local(conversationId = id, limit = PAGE) }
    }

    fun deleteConversation(id: String) {
        viewModelScope.launch {
            ai.conversations.delete(id)
            if (local.value.conversationId == id) local.update { Local(limit = PAGE) }
        }
    }

    fun deleteAllConversations() {
        viewModelScope.launch { ai.conversations.deleteAll(); local.update { Local(limit = PAGE) } }
    }

    fun onScreenResumed() {
        screenVisible.value = true
    }

    /** The microphone must never stay open, and speech must stop, whenever the screen is no longer in front. */
    fun onScreenStopped() {
        screenVisible.value = false
        ai.speechInput.cancel()
        stopSpeaking()
    }

    override fun onCleared() { ai.speechInput.release(); ai.speech.stop() }

    // ------------------------------------------------------------------ helpers

    private suspend fun ensureConversation(): String =
        local.value.conversationId ?: ai.conversations.create().also { id -> local.update { it.copy(conversationId = id) } }

    private fun decodeChoices(m: StoredMessage): List<ChoicePayload> =
        try { json.decodeFromString(ListSerializer(ChoicePayload.serializer()), m.payload.orEmpty()) } catch (_: Exception) { emptyList() }

    private fun latestPendingProposal(messages: List<StoredMessage>): ProposedAction? =
        messages.lastOrNull { it.kind == MessageKind.PROPOSAL && it.status == ActionStatus.PENDING.name }
            ?.payload?.let(ActionCodec::decode)

    private fun toUi(m: StoredMessage): UiMessage {
        val answer = if (m.kind == MessageKind.ANSWER) runCatching { json.decodeFromString(AnswerPayload.serializer(), m.payload.orEmpty()) }.getOrNull() else null
        val result = if (m.kind == MessageKind.RESULT) runCatching { json.decodeFromString(ResultPayload.serializer(), m.payload.orEmpty()) }.getOrNull() else null
        val action = if (m.kind == MessageKind.PROPOSAL) m.payload?.let(ActionCodec::decode) else null
        val hindi = when (m.kind) {
            MessageKind.PROPOSAL -> action?.card?.title?.let(AiStrings::containsDevanagari) ?: false
            MessageKind.ANSWER -> answer?.hindi ?: (AiStrings.isHindiSentence(m.text) || answer?.lines.orEmpty().any { AiStrings.isHindiSentence(it.label) })
            MessageKind.RESULT -> result?.hindi ?: AiStrings.isHindiSentence(m.text)
            MessageKind.ASSISTANT, MessageKind.CHOICES -> AiStrings.isHindiSentence(m.text)
            MessageKind.USER, MessageKind.ERROR -> null
        }
        return UiMessage(
            id = m.id, kind = m.kind, text = m.text, createdAt = m.createdAt, status = m.status,
            action = action,
            choices = if (m.kind == MessageKind.CHOICES) decodeChoices(m).map { it.label } else emptyList(),
            lines = answer?.lines?.map { AnswerLine(it.label, it.value) }.orEmpty(),
            loanId = answer?.loanId ?: result?.loanId, borrowerId = result?.borrowerId,
            error = if (m.kind == MessageKind.ERROR) errorFrom(m.payload) else null,
            heard = if (m.kind == MessageKind.USER) m.payload?.let { runCatching { json.decodeFromString(VoiceMeta.serializer(), it).heard }.getOrNull() }?.takeIf { it.trim() != m.text.trim() } else null,
            hindi = hindi,
        )
    }

    private fun errorFrom(name: String?): AiError? = when (name) {
        "NotConfigured" -> AiError.NotConfigured
        "InvalidApiKey" -> AiError.InvalidApiKey
        "KeyUnrecoverable" -> AiError.KeyUnrecoverable
        "QuotaExceeded" -> AiError.QuotaExceeded
        "RateLimited" -> AiError.RateLimited(null)
        "ModelUnavailable" -> AiError.ModelUnavailable
        "Network" -> AiError.Network
        "Timeout" -> AiError.Timeout
        "Server" -> AiError.Server(0)
        "InvalidResponse" -> AiError.InvalidResponse
        "ContentBlocked" -> AiError.ContentBlocked
        "UnsupportedRequest" -> AiError.UnsupportedRequest("")
        "Failed" -> null
        else -> null
    }

    private fun AiError?.isSetupError(): Boolean =
        this == AiError.NotConfigured || this == AiError.InvalidApiKey || this == AiError.KeyUnrecoverable

    /** AI errors are shown from their type (so wording follows the user's language); only local notes keep their own text. */
    private fun errorKey(e: AiError) = ""

    /** Conversation text that gives the model continuity. Only plain words: no proposals, ids or errors. */
    private fun toChat(m: StoredMessage): AiChatMessage? = when (m.kind) {
        MessageKind.USER -> AiChatMessage(ChatRole.USER, m.text)
        MessageKind.ASSISTANT, MessageKind.ANSWER, MessageKind.RESULT, MessageKind.CHOICES -> AiChatMessage(ChatRole.MODEL, m.text)
        MessageKind.PROPOSAL, MessageKind.ERROR -> null
    }

    companion object {
        const val PAGE = 40
        const val HISTORY_LIMIT = 100
        const val CONTEXT_MESSAGES = 12
        const val MAX_INPUT = 2000
        const val STATUS_OPEN = "OPEN"
        const val STATUS_CHOSE = "CHOSE:"
        const val STATUS_RETRIED = "RETRIED"
        const val STATUS_NOTE = "NOTE"
        const val NOTHING_SAVED = "Nothing was saved."
        const val NOTHING_SAVED_HI = "कुछ भी सेव नहीं हुआ।"
        const val CANCELLED_TEXT = "Okay, I haven't saved anything. Nothing was changed."
        const val CANCELLED_TEXT_HI = "ठीक है, मैंने कुछ भी सेव नहीं किया। कोई बदलाव नहीं हुआ।"
        private val SETUP_ERROR_NAMES = setOf("NotConfigured", "InvalidApiKey", "KeyUnrecoverable")
        /** AIza-style Google keys, or any long unbroken token that looks like a secret. */
        val LooksLikeKey = Regex("(?s).*(AIza[0-9A-Za-z_\\-]{30,}|\\bsk[_-][0-9A-Za-z_\\-]{20,}).*")

        fun factory(ai: AiServices) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = AssistantViewModel(ai) as T
        }
    }
}
