package com.daraza.app.ai

import android.content.Context
import com.daraza.app.ai.action.FinancialActionCoordinator
import com.daraza.app.ai.action.IntentValidator
import com.daraza.app.ai.action.LedgerGateway
import com.daraza.app.ai.action.RepositoryLedgerGateway
import com.daraza.app.ai.local.LocalConversationProvider
import com.daraza.app.ai.local.LocalInferenceEngine
import com.daraza.app.ai.local.LocalModelManager
import com.daraza.app.ai.conversation.ConversationRepository
import com.daraza.app.ai.conversation.RoomConversationRepository
import com.daraza.app.ai.gemini.GeminiConversationProvider
import com.daraza.app.ai.http.AiHttp
import com.daraza.app.ai.provider.AiError
import com.daraza.app.ai.provider.AiProviderSettings
import com.daraza.app.ai.provider.AiResult
import com.daraza.app.ai.provider.AiSettings
import com.daraza.app.ai.provider.ApiKeySource
import com.daraza.app.ai.provider.ConnectionResult
import com.daraza.app.ai.provider.ConversationProvider
import com.daraza.app.ai.provider.DataStoreAiProviderSettings
import com.daraza.app.ai.provider.ProviderId
import com.daraza.app.ai.provider.ProviderStatus
import com.daraza.app.ai.provider.SpeechToTextProvider
import com.daraza.app.ai.provider.TextToSpeechProvider
import com.daraza.app.ai.provider.toStatus
import com.daraza.app.ai.query.LedgerQueryService
import com.daraza.app.ai.sarvam.SarvamSpeechToTextProvider
import com.daraza.app.ai.sarvam.SarvamTextToSpeechProvider
import com.daraza.app.ai.security.AesGcmCipher
import com.daraza.app.ai.security.AndroidBiometricAuthenticator
import com.daraza.app.ai.security.AndroidKeystoreKeySource
import com.daraza.app.ai.security.CredentialLoad
import com.daraza.app.ai.security.CredentialRevealService
import com.daraza.app.ai.security.DeviceAuthenticator
import com.daraza.app.ai.security.PinManager
import com.daraza.app.ai.security.SaveResult
import com.daraza.app.ai.security.SecureCredentialManager
import com.daraza.app.ai.security.credentialBlobStore
import com.daraza.app.ai.security.pinStore
import com.daraza.app.ai.voice.AndroidDeviceSpeaker
import com.daraza.app.ai.speech.AndroidSpeechEngine
import com.daraza.app.ai.speech.NativeSpeechEngine
import com.daraza.app.ai.speech.RecorderSarvamVoice
import com.daraza.app.ai.speech.SpeechInput
import com.daraza.app.ai.speech.SpeechInputManager
import com.daraza.app.ai.voice.MediaAudioPlayer
import com.daraza.app.ai.voice.SpeechOutput
import com.daraza.app.ai.voice.VoiceRecordingManager
import com.daraza.app.data.local.ConversationDao
import com.daraza.app.domain.repository.BorrowerRepository
import com.daraza.app.domain.repository.LoanRepository
import com.daraza.app.domain.repository.PortfolioRepository
import com.daraza.app.domain.repository.RepaymentRepository
import java.time.Clock
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient

/** Reads a provider's key from the encrypted vault at the moment of each request. Nothing is cached in a field. */
class CredentialApiKeySource(private val credentials: SecureCredentialManager, private val provider: ProviderId) : ApiKeySource {
    override suspend fun apiKey(): AiResult<String> = when (val l = credentials.load(provider)) {
        is CredentialLoad.Present -> AiResult.Success(l.key)
        CredentialLoad.Missing -> AiResult.Failure(AiError.NotConfigured)
        CredentialLoad.Unrecoverable -> AiResult.Failure(AiError.KeyUnrecoverable)
    }
}

/**
 * Everything the AI features need, built once. Features read these through `AppContainer.ai`, so tests can hand in fakes
 * (scripted providers, an in-memory vault, a fake microphone) without changing any screen.
 */
class AiServices(
    val credentials: SecureCredentialManager,
    val pin: PinManager,
    val reveal: CredentialRevealService,
    val deviceAuth: DeviceAuthenticator,
    val settings: AiProviderSettings,
    val gemini: ConversationProvider,
    val speechToText: SpeechToTextProvider,
    val textToSpeech: TextToSpeechProvider,
    val ledger: LedgerGateway,
    val engine: AssistantEngine,
    val coordinator: FinancialActionCoordinator,
    val conversations: ConversationRepository,
    val speechInput: SpeechInput,
    val nativeSpeech: NativeSpeechEngine,
    val speech: SpeechOutput,
    private val clock: Clock,
    val isHindi: suspend () -> Boolean = { false },
    val localInferenceEngine: LocalInferenceEngine? = null,
    val localModelManager: LocalModelManager? = null,
) {
    /**
     * What to show for a provider right now. Saving a key makes it CONFIGURED, never CONNECTED: only a successful live test
     * stores CONNECTED, and replacing or deleting the key resets it.
     */
    suspend fun status(provider: ProviderId, stored: AiSettings? = null): ProviderStatus {
        val s = stored ?: settings.current()
        return when (credentials.load(provider)) {
            CredentialLoad.Missing -> ProviderStatus.NOT_CONFIGURED
            CredentialLoad.Unrecoverable -> ProviderStatus.KEY_UNRECOVERABLE
            is CredentialLoad.Present -> s.state(provider).status.takeIf { it != ProviderStatus.NOT_CONFIGURED && it != ProviderStatus.KEY_UNRECOVERABLE } ?: ProviderStatus.CONFIGURED
        }
    }

    suspend fun saveKey(provider: ProviderId, rawKey: String): SaveResult {
        val r = credentials.save(provider, rawKey)
        if (r == SaveResult.Saved) settings.setStatus(provider, ProviderStatus.CONFIGURED)
        return r
    }

    suspend fun deleteKey(provider: ProviderId) {
        credentials.delete(provider)
        settings.setStatus(provider, ProviderStatus.NOT_CONFIGURED)
    }

    /** Runs a real request and records the outcome. Sarvam has no key-check endpoint, so its test is a tiny speech request. */
    suspend fun testConnection(provider: ProviderId): ConnectionResult {
        val result = if (provider == ProviderId.GEMINI) gemini.testConnection() else textToSpeech.testConnection()
        settings.setStatus(provider, result.toStatus(), clock.millis())
        return result
    }

    /** Called when real use shows a key is bad, so Settings does not keep claiming "Connected". */
    suspend fun noteFailure(provider: ProviderId, error: AiError) {
        if (error == AiError.InvalidApiKey) settings.setStatus(provider, ProviderStatus.INVALID_KEY, clock.millis())
        if (error == AiError.KeyUnrecoverable) settings.setStatus(provider, ProviderStatus.KEY_UNRECOVERABLE, clock.millis())
    }

    companion object {
        fun create(
            context: Context,
            conversationDao: ConversationDao,
            portfolio: PortfolioRepository,
            borrowers: BorrowerRepository,
            loans: LoanRepository,
            repayments: RepaymentRepository,
            clock: Clock,
            today: () -> LocalDate,
            isHindi: suspend () -> Boolean = { false },
            localInferenceEngine: LocalInferenceEngine? = null,
            localModelManager: LocalModelManager? = null,
        ): AiServices {
            val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val http: OkHttpClient = AiHttp.newClient()
            val credentials = SecureCredentialManager(AesGcmCipher(AndroidKeystoreKeySource()), credentialBlobStore(context))
            val pin = PinManager(pinStore(context))
            val settings = DataStoreAiProviderSettings(context)
            val geminiKeys = CredentialApiKeySource(credentials, ProviderId.GEMINI)
            val sarvamKeys = CredentialApiKeySource(credentials, ProviderId.SARVAM)
            val gemini = GeminiConversationProvider(
                http,
                geminiKeys,
                model = { settings.current().geminiModel },
                fallbackModels = { settings.current().geminiFallbackModels() },
            )
            val tts = SarvamTextToSpeechProvider(http, sarvamKeys)
            val stt = SarvamSpeechToTextProvider(http, sarvamKeys, connectionTest = { tts.testConnection() })
            val nativeSpeech = AndroidSpeechEngine(context)
            val speechInput = SpeechInputManager(
                nativeSpeech,
                RecorderSarvamVoice(VoiceRecordingManager(context, appScope), stt) { credentials.load(ProviderId.SARVAM) is CredentialLoad.Present },
                android.os.Build.VERSION.SDK_INT, context.packageName, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            )
            val effectiveHindi: suspend () -> Boolean = {
                isHindi() || settings.current().voice.replyLanguage.equals("hi-IN", ignoreCase = true)
            }
            val ledger = RepositoryLedgerGateway(portfolio, loans, repayments, today, borrowers)
            val localProvider = localInferenceEngine?.let { LocalConversationProvider(it) }
            val engine = AssistantEngine(gemini, IntentValidator(ledger, isHindi = effectiveHindi), LedgerQueryService(ledger, isHindi = effectiveHindi), settings, today, localProvider)
            val coordinator = FinancialActionCoordinator(borrowers, loans, repayments, ledger, clock, isHindi = effectiveHindi)
            val speech = SpeechOutput(
                tts, MediaAudioPlayer(context), AndroidDeviceSpeaker(context),
                sarvamConfigured = { credentials.load(ProviderId.SARVAM) is CredentialLoad.Present },
                speakerFor = { settings.current().voice.speaker.ifBlank { null } },
            )
            return AiServices(
                credentials, pin, CredentialRevealService(credentials, pin), AndroidBiometricAuthenticator(context), settings, gemini, stt, tts,
                ledger, engine, coordinator, RoomConversationRepository(conversationDao, clock), speechInput, nativeSpeech, speech, clock, effectiveHindi, localInferenceEngine, localModelManager,
            )
        }
    }
}
