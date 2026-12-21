package com.daraza.app.ai

import android.content.Context
import androidx.fragment.app.FragmentActivity
import com.daraza.app.ai.action.FinancialActionCoordinator
import com.daraza.app.ai.action.IntentValidator
import com.daraza.app.ai.action.RepositoryLedgerGateway
import com.daraza.app.ai.conversation.RoomConversationRepository
import com.daraza.app.ai.local.LocalConversationProvider
import com.daraza.app.ai.local.LocalInferenceEngine
import com.daraza.app.ai.provider.AiChatMessage
import com.daraza.app.ai.provider.AiError
import com.daraza.app.ai.provider.AiResult
import com.daraza.app.ai.provider.AudioResult
import com.daraza.app.ai.provider.ChatOptions
import com.daraza.app.ai.provider.ChatResponse
import com.daraza.app.ai.provider.ConnectionResult
import com.daraza.app.ai.provider.ConversationProvider
import com.daraza.app.ai.provider.InMemoryAiProviderSettings
import com.daraza.app.ai.provider.SpeechToTextProvider
import com.daraza.app.ai.provider.TextToSpeechProvider
import com.daraza.app.ai.provider.TranscriptionResult
import com.daraza.app.ai.query.LedgerQueryService
import com.daraza.app.ai.sarvam.WavInfo
import com.daraza.app.ai.security.AesGcmCipher
import com.daraza.app.ai.security.BiometricOutcome
import com.daraza.app.ai.security.CredentialRevealService
import com.daraza.app.ai.security.DeviceAuthenticator
import com.daraza.app.ai.security.InMemoryCredentialBlobStore
import com.daraza.app.ai.security.InMemoryPinStore
import com.daraza.app.ai.security.KeySource
import com.daraza.app.ai.security.PinHasher
import com.daraza.app.ai.security.PinManager
import com.daraza.app.ai.security.SecureCredentialManager
import com.daraza.app.ai.voice.AudioPlayer
import com.daraza.app.ai.speech.AndroidSpeechEngine
import com.daraza.app.ai.speech.SpeechCapabilities
import com.daraza.app.ai.speech.SpeechError
import com.daraza.app.ai.speech.SpeechInput
import com.daraza.app.ai.speech.SpeechInputEvent
import com.daraza.app.ai.speech.SpeechInputState
import com.daraza.app.ai.speech.SpeechPhase
import com.daraza.app.ai.speech.SpeechProvider
import com.daraza.app.ai.speech.SpeechRequest
import com.daraza.app.ai.speech.StartResult
import com.daraza.app.ai.voice.DeviceSpeaker
import com.daraza.app.ai.voice.RecordingState
import com.daraza.app.ai.voice.SpeechOutput
import com.daraza.app.ai.voice.StartOutcome
import com.daraza.app.data.local.DarazaDatabase
import com.daraza.app.data.repository.RoomLendingRepositories
import com.daraza.app.data.repository.RoomPortfolioRepository
import java.io.File
import java.time.Clock
import java.time.LocalDate
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow

/** Replies come from a queue; every request is recorded. [delayMillis] simulates a slow network. */
class ScriptedGemini : ConversationProvider {
    val queue = java.util.concurrent.ConcurrentLinkedQueue<AiResult<ChatResponse>>()
    val requests = java.util.Collections.synchronizedList(mutableListOf<List<AiChatMessage>>())
    @Volatile var delayMillis = 0L
    @Volatile var connection: ConnectionResult = ConnectionResult.Connected
    override suspend fun testConnection(): ConnectionResult = connection
    override suspend fun sendMessage(messages: List<AiChatMessage>, options: ChatOptions): AiResult<ChatResponse> {
        requests += messages
        if (delayMillis > 0) kotlinx.coroutines.delay(delayMillis)
        return queue.poll() ?: AiResult.Failure(AiError.Network)
    }
    fun reply(json: String) { queue.add(AiResult.Success(ChatResponse(json))) }
    fun fail(e: AiError) { queue.add(AiResult.Failure(e)) }
}

class FakeStt(var result: AiResult<TranscriptionResult> = AiResult.Success(TranscriptionResult("hello", "en-IN", 0.9))) : SpeechToTextProvider {
    val calls = mutableListOf<Pair<String, String?>>()
    override suspend fun testConnection(): ConnectionResult = ConnectionResult.Connected
    override suspend fun transcribe(audio: File, language: String?, mode: String?): AiResult<TranscriptionResult> { calls += audio.name to language; return result }
}

class FakeTts(var result: AiResult<AudioResult> = AiResult.Success(AudioResult(WavInfo.header(100, 22050) + ByteArray(100), "audio/wav", "en-IN"))) : TextToSpeechProvider {
    val spoken = mutableListOf<Pair<String, String>>()
    var connection: ConnectionResult = ConnectionResult.Connected
    override suspend fun testConnection() = connection
    override suspend fun speak(text: String, language: String, speaker: String?): AiResult<AudioResult> { spoken += text to language; return result }
}

/**
 * Speech input under the test's control: the test decides when the recogniser is ready, what it hears, and how it ends.
 * The REAL manager's behaviour (selection, sessions, callbacks) is covered by the JVM tests; here the screens are exercised.
 */
class FakeSpeechInput : SpeechInput {
    private val _state = MutableStateFlow(SpeechInputState())
    override val state: StateFlow<SpeechInputState> = _state
    private val channel = kotlinx.coroutines.channels.Channel<SpeechInputEvent>(64)
    override val events: kotlinx.coroutines.flow.Flow<SpeechInputEvent> = channel.receiveAsFlow()
    var permitted = true
    var startResult: StartResult = StartResult.Started
    var caps = SpeechCapabilities(defaultServiceAvailable = true, onDeviceAvailable = true, sarvamConfigured = false, sdkInt = 34)
    val requests = java.util.Collections.synchronizedList(mutableListOf<SpeechRequest>())
    @Volatile var cancelCount = 0
    @Volatile var stopCount = 0
    @Volatile var retryCount = 0
    @Volatile var releaseCount = 0
    @Volatile var discardCount = 0
    /** When true, [start] leaves the session in INITIALIZING (microphone not open yet) until the test calls [listening]. */
    var stayInitializing = false

    override fun hasMicrophonePermission() = permitted
    override suspend fun capabilities() = caps
    override suspend fun start(request: SpeechRequest): StartResult {
        requests += request
        if (!permitted) return StartResult.NeedsPermission
        if (startResult == StartResult.Started) _state.value = SpeechInputState(phase = if (stayInitializing) SpeechPhase.INITIALIZING else SpeechPhase.LISTENING, provider = SpeechProvider.ANDROID_DEFAULT, elapsedMillis = if (stayInitializing) 0 else 3_000)
        return startResult
    }
    override fun stop() { stopCount++; _state.value = _state.value.copy(phase = SpeechPhase.PROCESSING) }
    override fun cancel() { if (_state.value.phase != SpeechPhase.IDLE) { cancelCount++; _state.value = SpeechInputState(); channel.trySend(SpeechInputEvent.Cancelled) } }
    override suspend fun retry(request: SpeechRequest) { retryCount++; requests += request }
    override fun discardPending() { discardCount++ }
    override fun release() { releaseCount++; _state.value = SpeechInputState() }

    // ---- driven by tests
    fun listening() { _state.value = _state.value.copy(phase = SpeechPhase.LISTENING, elapsedMillis = 3_000) }
    fun hear(partial: String) { _state.value = _state.value.copy(partial = partial) }
    fun finalText(text: String, provider: SpeechProvider = SpeechProvider.ANDROID_DEFAULT, incomplete: Boolean = false) { _state.value = SpeechInputState(); channel.trySend(SpeechInputEvent.Final(text, provider, incomplete = incomplete)) }
    fun fail(error: SpeechError, heardSoFar: String = "", canRetry: Boolean = error.retryable, provider: SpeechProvider? = SpeechProvider.ANDROID_DEFAULT) { _state.value = SpeechInputState(); channel.trySend(SpeechInputEvent.Failed(error, provider, canRetry, heardSoFar)) }
    fun note(reason: SpeechInputEvent.ProviderNote.Reason, used: SpeechProvider) { channel.trySend(SpeechInputEvent.ProviderNote(used, reason)) }
}

class FakeDeviceAuth(var available: Boolean = false, var outcome: BiometricOutcome = BiometricOutcome.Success) : DeviceAuthenticator {
    var prompts = 0
    override fun isAvailable() = available
    override suspend fun authenticate(activity: FragmentActivity, title: String, subtitle: String, usePinText: String?): BiometricOutcome { prompts++; return outcome }
}

class FakeAudioPlayer : AudioPlayer {
    var played = 0
    override suspend fun play(audio: AudioResult): Boolean { played++; return true }
    override fun stop() {}
}

class FakeDeviceSpeaker(var languages: Set<String> = emptySet()) : DeviceSpeaker {
    val spoken = mutableListOf<Pair<String, String>>()
    private var pending: kotlinx.coroutines.CompletableDeferred<Boolean>? = null
    override var wasInterrupted: Boolean = false
    var holdPlayback: Boolean = false

    override suspend fun canSpeak(languageTag: String) = languageTag in languages
    override suspend fun speak(text: String, languageTag: String): Boolean {
        spoken += text to languageTag
        if (!holdPlayback) return true
        wasInterrupted = false
        val p = kotlinx.coroutines.CompletableDeferred<Boolean>()
        pending = p
        return p.await()
    }
    override fun stop() {
        wasInterrupted = true
        pending?.complete(false)
        pending = null
    }
    override fun shutdown() { stop() }
}

class MemoryKeys : KeySource {
    private var key: SecretKey? = null
    override fun getOrCreate(): SecretKey = key ?: KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { key = it }
    override fun getExisting(): SecretKey? = key
    override fun delete() { key = null }
}

class FastPinHasher : PinHasher() { override fun calibrate() = 1_000 }

/** Everything the fakes expose, with the real engine, real repositories and a real (in-memory) Room underneath. */
class TestAi(val services: AiServices, val gemini: ScriptedGemini, val stt: FakeStt, val tts: FakeTts, val voice: FakeSpeechInput, val deviceAuth: FakeDeviceAuth, val player: FakeAudioPlayer, val device: FakeDeviceSpeaker, val keys: MemoryKeys)

object TestAiFactory {
    fun build(
        context: Context,
        db: DarazaDatabase,
        lending: RoomLendingRepositories,
        clock: Clock,
        today: LocalDate,
        isHindi: suspend () -> Boolean = { false },
        localInferenceEngine: LocalInferenceEngine? = null,
        localProvider: ConversationProvider? = localInferenceEngine?.let(::LocalConversationProvider),
    ): TestAi {
        val gemini = ScriptedGemini(); val stt = FakeStt(); val tts = FakeTts(); val keys = MemoryKeys()
        val speechInput = FakeSpeechInput(); val auth = FakeDeviceAuth(); val player = FakeAudioPlayer(); val device = FakeDeviceSpeaker()
        val credentials = SecureCredentialManager(AesGcmCipher(keys), InMemoryCredentialBlobStore())
        val pin = PinManager(InMemoryPinStore(), FastPinHasher())
        val settings = InMemoryAiProviderSettings()
        val ledger = RepositoryLedgerGateway(RoomPortfolioRepository(db), lending.loans, lending.repayments, { today }, lending.borrowers)
        val effectiveHindi: suspend () -> Boolean = {
            isHindi() || settings.current().voice.replyLanguage.equals("hi-IN", ignoreCase = true)
        }
        val engine = AssistantEngine(gemini, IntentValidator(ledger, isHindi = effectiveHindi), LedgerQueryService(ledger, isHindi = effectiveHindi), settings, { today }, localProvider)
        val coordinator = FinancialActionCoordinator(lending.borrowers, lending.loans, lending.repayments, ledger, clock, isHindi = effectiveHindi)
        val speech = SpeechOutput(tts, player, device, sarvamConfigured = { true }, speakerFor = { null })
        val services = AiServices(
            credentials, pin, CredentialRevealService(credentials, pin), auth, settings, gemini, stt, tts, ledger, engine, coordinator,
            RoomConversationRepository(db.conversationDao(), clock), speechInput, AndroidSpeechEngine(context), speech, clock, effectiveHindi,
            localInferenceEngine = localInferenceEngine,
        )
        return TestAi(services, gemini, stt, tts, speechInput, auth, player, device, keys)
    }
}
