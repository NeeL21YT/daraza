package com.daraza.app.ai.speech

import com.daraza.app.ai.provider.AiError
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** Who turns the user's voice into text. */
enum class SpeechProvider {
    /** Android's `SpeechRecognizer` using whatever recognition service the phone has installed. */
    ANDROID_DEFAULT,
    /** Android's on-device `SpeechRecognizer` (API 31+), when the phone offers one. */
    ANDROID_ON_DEVICE,
    /** Sarvam Saaras v4 (optional, the user's own key). Audio is uploaded to Sarvam. */
    SARVAM,
}

/** The user's choice in Settings. */
enum class RecognitionPreference { AUTOMATIC, PREFER_ON_DEVICE, PREFER_DEVICE_SERVICE, SARVAM }

enum class SpeechPhase {
    IDLE,
    /** The recognizer is being set up. The microphone is NOT open yet. */
    INITIALIZING,
    /** The microphone is open. This is the only phase that may show a "listening" indicator. */
    LISTENING,
    /** Speech has ended and the text is being produced. The microphone is closed. */
    PROCESSING,
}

data class SpeechInputState(
    val phase: SpeechPhase = SpeechPhase.IDLE,
    /** Words heard so far (native recognition only). Shown live, never acted on. */
    val partial: String = "",
    /** 0..1, loudness for the on-screen indicator. */
    val level: Float = 0f,
    val elapsedMillis: Long = 0,
    val provider: SpeechProvider? = null,
    /** The language the service reports it detected, when it reports one (API 34+). */
    val detectedLanguage: String? = null,
)

/** Everything that can go wrong, in terms a person can act on. Never contains audio or transcript text. */
sealed interface SpeechError {
    /** True if trying again could simply work. */
    val retryable: Boolean get() = false

    /** No recognition service on this phone (for example a phone without Google services). */
    data object ServiceUnavailable : SpeechError
    data object OnDeviceUnavailable : SpeechError
    data object PermissionDenied : SpeechError
    data object Network : SpeechError { override val retryable get() = true }
    data object NoMatch : SpeechError { override val retryable get() = true }
    data object SpeechTimeout : SpeechError { override val retryable get() = true }
    data object Busy : SpeechError { override val retryable get() = true }
    data object LanguageNotSupported : SpeechError
    /** The language is supported but its on-device pack is not installed. */
    data object LanguageUnavailable : SpeechError
    data object ServiceDisconnected : SpeechError { override val retryable get() = true }
    data object TooManyRequests : SpeechError { override val retryable get() = true }
    data object Audio : SpeechError { override val retryable get() = true }
    data object Client : SpeechError { override val retryable get() = true }
    data object Server : SpeechError { override val retryable get() = true }
    data object SarvamNotConfigured : SpeechError
    data object MicrophoneUnavailable : SpeechError
    /** Sarvam failed for a reason described by the AI error ([AiError]). */
    data class Sarvam(val error: AiError) : SpeechError { override val retryable get() = error.retryable }
    data class Unknown(val code: Int) : SpeechError { override val retryable get() = true }
}

sealed interface SpeechInputEvent {
    /**
     * The text, exactly as the service produced it (never translated or transliterated). [incomplete] is true when recognition
     * ended abnormally and this is only what had been heard so far: it is still delivered, never discarded.
     */
    data class Final(
        val text: String,
        val provider: SpeechProvider,
        val language: String? = null,
        val alternatives: List<String> = emptyList(),
        val incomplete: Boolean = false,
    ) : SpeechInputEvent

    /** [canRetry] is true when the recording is still held (Sarvam) or a retry is meaningful. [heardSoFar] is any text that was recognised. */
    data class Failed(val error: SpeechError, val provider: SpeechProvider?, val canRetry: Boolean, val heardSoFar: String = "") : SpeechInputEvent
    data object Cancelled : SpeechInputEvent
    /** A provider other than the preferred one is being used, and the user should be told why. */
    data class ProviderNote(val used: SpeechProvider, val reason: Reason) : SpeechInputEvent {
        enum class Reason { ON_DEVICE_NOT_AVAILABLE, DEVICE_SERVICE_NOT_AVAILABLE, LANGUAGE_NOT_SUPPORTED_NATIVELY }
    }
}

sealed interface StartResult {
    data object Started : StartResult
    data object NeedsPermission : StartResult
    data class Unavailable(val error: SpeechError) : StartResult
}

data class SpeechRequest(
    /** `unknown` (automatic), `hi-en`, `hinglish`, or a language tag such as `hi-IN`. */
    val language: String,
    val preference: RecognitionPreference,
    val allowSarvamFallback: Boolean,
    /** The assistant's reply language tag; used to pick the starting script for bilingual modes. */
    val replyLanguage: String = "en-IN",
    /** Ledger borrower names passed as API 33+ biasing hints so recognisers prefer e.g. "Laxmi" over "Lakshmi". */
    val borrowerHints: List<String> = emptyList(),
    /** Optional 1-tap `en-IN` / `hi-IN` script override chosen from the Assistant bar when `hi-en` is active. */
    val preferredScriptTag: String? = null,
)

/** What the assistant needs from speech input. Faked in UI tests; implemented by [SpeechInputManager]. */
interface SpeechInput {
    val state: StateFlow<SpeechInputState>
    val events: Flow<SpeechInputEvent>
    fun hasMicrophonePermission(): Boolean
    suspend fun capabilities(): SpeechCapabilities
    /** Starts listening with exactly one recognizer. Any session already running is cancelled first. */
    suspend fun start(request: SpeechRequest): StartResult
    /** Ends the user's turn: delivers the final text. */
    fun stop()
    /** Abandons the session; nothing is delivered. The microphone is released immediately. */
    fun cancel()
    /** Retries after a failure that kept the recording (Sarvam). */
    suspend fun retry(request: SpeechRequest)
    /** Drops anything held for a retry. */
    fun discardPending()
    fun release()
}

data class SpeechCapabilities(
    val defaultServiceAvailable: Boolean,
    val onDeviceAvailable: Boolean,
    val sarvamConfigured: Boolean,
    val sdkInt: Int,
) {
    /** Language detection and switching were added to Android's recognizer in API 34; whether a service honours them is up to it. */
    val languageDetectionPossible: Boolean get() = sdkInt >= 34
    val contextualBiasingPossible: Boolean get() = sdkInt >= 33
    val anyNativeAvailable: Boolean get() = defaultServiceAvailable || onDeviceAvailable
}

internal fun <T> newEventChannel(): Channel<T> = Channel(capacity = 16)
