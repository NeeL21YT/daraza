package com.daraza.app.ai.speech

import com.daraza.app.ai.provider.AiError
import com.daraza.app.ai.provider.AiLanguages
import com.daraza.app.ai.provider.AiResult
import com.daraza.app.ai.provider.SpeechToTextProvider
import com.daraza.app.ai.provider.TranscriptionResult
import com.daraza.app.ai.voice.AudioRecorder
import com.daraza.app.ai.voice.RecordingState
import com.daraza.app.ai.voice.StartOutcome
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** The optional Sarvam path: records with the app's own recorder and sends the audio to Saaras v4. */
interface SarvamVoice {
    suspend fun configured(): Boolean
    fun hasPermission(): Boolean
    fun start(): StartOutcome
    val state: StateFlow<RecordingState>
    /** Stops recording and transcribes. A recording that failed for a temporary reason is kept for [retry]. */
    suspend fun finish(language: String, mode: String?): AiResult<TranscriptionResult>
    suspend fun retry(language: String, mode: String?): AiResult<TranscriptionResult>
    fun cancel()
    fun discard()
}

class RecorderSarvamVoice(
    private val recorder: AudioRecorder,
    private val stt: SpeechToTextProvider,
    private val hasKey: suspend () -> Boolean,
) : SarvamVoice {
    private var pending: File? = null
    override suspend fun configured() = hasKey()
    override fun hasPermission() = recorder.hasPermission()
    override fun start() = recorder.start()
    override val state get() = recorder.state

    override suspend fun finish(language: String, mode: String?): AiResult<TranscriptionResult> =
        when (val r = recorder.stop()) {
            is AiResult.Failure -> r
            is AiResult.Success -> { pending = r.value; transcribePending(language, mode) }
        }

    override suspend fun retry(language: String, mode: String?): AiResult<TranscriptionResult> =
        if (pending == null) AiResult.Failure(AiError.EmptyAudio) else transcribePending(language, mode)

    private suspend fun transcribePending(language: String, mode: String?): AiResult<TranscriptionResult> {
        val file = pending ?: return AiResult.Failure(AiError.EmptyAudio)
        val result = stt.transcribe(file, language, mode)
        // Keep the recording only when trying again could work; otherwise it is deleted straight away.
        if (result is AiResult.Success || (result as AiResult.Failure).error.retryable.not()) discard()
        return result
    }

    override fun cancel() { recorder.cancel(); discard() }
    override fun discard() { pending?.delete(); pending = null }
}

/**
 * ONE place that owns speech input. It:
 *  - chooses the provider from the user's preference and what the phone offers ([ProviderSelection]);
 *  - runs exactly one recognizer at a time and destroys it the moment a session ends, so the microphone is never left open;
 *  - ignores late or duplicate callbacks from a session that has already finished;
 *  - never delivers anything except text for the user to review: it cannot start a financial action.
 * Call it from the main thread (Android delivers recognizer callbacks there).
 */
class SpeechInputManager(
    private val engine: NativeSpeechEngine,
    private val sarvam: SarvamVoice,
    private val sdk: Int,
    private val packageName: String,
    private val scope: CoroutineScope,
    private val startTimeoutMillis: Long = 6_000,
    private val stopTimeoutMillis: Long = 8_000,
    private val maxListenMillis: Long = 60_000,
) : SpeechInput {

    private class Active(val id: Int, val provider: SpeechProvider) {
        var native: NativeSession? = null
        var done = false
        var lastPartial = ""
        var detected: String? = null
        var listeningSince = 0L
        val jobs = ArrayList<Job>()
    }

    private val _state = MutableStateFlow(SpeechInputState())
    override val state: StateFlow<SpeechInputState> = _state
    private val channel: Channel<SpeechInputEvent> = newEventChannel()
    override val events: Flow<SpeechInputEvent> = channel.receiveAsFlow()
    private var nextId = 0
    private var session: Active? = null
    private var clock: () -> Long = { System.nanoTime() / 1_000_000 }
    internal fun useClock(c: () -> Long) { clock = c }
    private var lastRequest: SpeechRequest? = null

    override fun hasMicrophonePermission() = engine.hasMicrophonePermission()

    override suspend fun capabilities() = SpeechCapabilities(engine.defaultAvailable(), engine.onDeviceAvailable(), sarvam.configured(), sdk)

    // ------------------------------------------------------------------ starting

    override suspend fun start(request: SpeechRequest): StartResult {
        endSession(silently = true) // never two recognizers
        lastRequest = request
        val caps = capabilities()
        val choice = when (val o = ProviderSelection.choose(request.preference, caps, request.allowSarvamFallback)) {
            is ProviderSelection.Outcome.Refuse -> return StartResult.Unavailable(o.error)
            is ProviderSelection.Outcome.Use -> o.choice
        }
        choice.note?.let { channel.trySend(SpeechInputEvent.ProviderNote(choice.provider, it)) }
        return begin(choice.provider, request)
    }

    private fun begin(provider: SpeechProvider, request: SpeechRequest): StartResult =
        if (provider == SpeechProvider.SARVAM) beginSarvam(request) else beginNative(provider, request)

    private fun beginNative(provider: SpeechProvider, request: SpeechRequest): StartResult {
        if (!engine.hasMicrophonePermission()) return StartResult.NeedsPermission
        val active = Active(++nextId, provider)
        val callbacks = object : NativeCallbacks {
            private fun live() = session === active && !active.done
            override fun onReady() { if (live()) onNativeReady(active) }
            override fun onBeginning() = Unit
            override fun onLevel(level: Float) { if (live()) _state.value = _state.value.copy(level = level) }
            override fun onEndOfSpeech() { if (live() && _state.value.phase == SpeechPhase.LISTENING) _state.value = _state.value.copy(phase = SpeechPhase.PROCESSING, level = 0f) }
            override fun onPartial(text: String) { if (live() && text.isNotBlank()) { active.lastPartial = text; _state.value = _state.value.copy(partial = text) } }
            override fun onResults(texts: List<String>, detectedLanguage: String?) { if (live()) onNativeResults(active, texts, detectedLanguage ?: active.detected) }
            override fun onError(code: Int) { if (live()) onNativeError(active, SpeechErrors.fromNative(code), request) }
            override fun onLanguageDetected(tag: String) { if (live()) { active.detected = tag; _state.value = _state.value.copy(detectedLanguage = tag) } }
        }
        val native = engine.open(provider, callbacks)
            ?: return StartResult.Unavailable(if (provider == SpeechProvider.ANDROID_ON_DEVICE) SpeechError.OnDeviceUnavailable else SpeechError.ServiceUnavailable)
        active.native = native
        session = active
        _state.value = SpeechInputState(phase = SpeechPhase.INITIALIZING, provider = provider)
        try {
            native.start(RecognizerIntentSpec.build(request.language, provider == SpeechProvider.ANDROID_ON_DEVICE, sdk, packageName, request.replyLanguage, request.borrowerHints, request.preferredScriptTag))
        } catch (_: Exception) {
            endSession(silently = true)
            return StartResult.Unavailable(SpeechError.ServiceUnavailable)
        }
        // A recognition service that never becomes ready must not leave the screen waiting.
        active.jobs += scope.launch { delay(startTimeoutMillis); if (session === active && !active.done && _state.value.phase == SpeechPhase.INITIALIZING) failNative(active, SpeechError.ServiceUnavailable) }
        return StartResult.Started
    }

    private fun onNativeReady(a: Active) {
        a.listeningSince = clock()
        _state.value = _state.value.copy(phase = SpeechPhase.LISTENING)
        a.jobs += scope.launch {
            while (session === a && !a.done) {
                delay(250)
                val elapsed = clock() - a.listeningSince
                if (_state.value.phase == SpeechPhase.LISTENING) _state.value = _state.value.copy(elapsedMillis = elapsed)
                if (elapsed >= maxListenMillis) { stop(); break }
            }
        }
    }

    private fun beginSarvam(request: SpeechRequest): StartResult {
        if (!sarvam.hasPermission()) return StartResult.NeedsPermission
        when (sarvam.start()) {
            StartOutcome.Started -> Unit
            StartOutcome.NoPermission -> return StartResult.NeedsPermission
            StartOutcome.Busy -> return StartResult.Unavailable(SpeechError.Busy)
            StartOutcome.MicrophoneUnavailable -> return StartResult.Unavailable(SpeechError.MicrophoneUnavailable)
        }
        val active = Active(++nextId, SpeechProvider.SARVAM)
        session = active
        _state.value = SpeechInputState(phase = SpeechPhase.LISTENING, provider = SpeechProvider.SARVAM)
        active.jobs += scope.launch {
            sarvam.state.collect { r ->
                if (session !== active || active.done) return@collect
                when (r) {
                    is RecordingState.Recording -> _state.value = _state.value.copy(elapsedMillis = r.elapsedMillis, level = r.level)
                    // The recorder stopped by itself (30 second limit): carry on exactly as if the user pressed Stop.
                    RecordingState.Idle -> if (_state.value.phase == SpeechPhase.LISTENING && _state.value.elapsedMillis > 0) stop()
                }
            }
        }
        return StartResult.Started
    }

    // ------------------------------------------------------------------ finishing

    private fun onNativeResults(a: Active, texts: List<String>, detected: String?) {
        val first = texts.firstOrNull { it.isNotBlank() }
        finish(a)
        if (first == null) {
            if (a.lastPartial.isNotBlank()) channel.trySend(SpeechInputEvent.Final(a.lastPartial, a.provider, detected, incomplete = true))
            else channel.trySend(SpeechInputEvent.Failed(SpeechError.NoMatch, a.provider, canRetry = true))
        } else {
            channel.trySend(SpeechInputEvent.Final(first, a.provider, detected, alternatives = texts.filter { it.isNotBlank() }.drop(1)))
        }
    }

    private fun onNativeError(a: Active, error: SpeechError, request: SpeechRequest) {
        val sarvamOk = request.allowSarvamFallback && AiLanguages.byCode(SpeechLanguageChoice.primaryTag(request.language))?.sarvamStt != false
        if ((error == SpeechError.LanguageNotSupported || error == SpeechError.LanguageUnavailable) && sarvamOk) {
            // The language cannot be recognised natively: switch to Sarvam only because the user switched that fallback on, and say so.
            scope.launch {
                if (sarvam.configured()) {
                    finish(a)
                    channel.trySend(SpeechInputEvent.ProviderNote(SpeechProvider.SARVAM, SpeechInputEvent.ProviderNote.Reason.LANGUAGE_NOT_SUPPORTED_NATIVELY))
                    val r = beginSarvam(request)
                    if (r != StartResult.Started) channel.trySend(SpeechInputEvent.Failed(error, SpeechProvider.SARVAM, canRetry = false))
                } else failNative(a, error)
            }
            return
        }
        failNative(a, error)
    }

    private fun failNative(a: Active, error: SpeechError) {
        val heard = a.lastPartial
        finish(a)
        channel.trySend(SpeechInputEvent.Failed(error, a.provider, canRetry = error.retryable, heardSoFar = heard))
    }

    /** Tears a native session down completely: timers stopped, recognizer destroyed (microphone released), state back to idle. */
    private fun finish(a: Active) {
        a.done = true
        a.jobs.forEach { it.cancel() }
        a.native?.destroy()
        if (session === a) { session = null; _state.value = SpeechInputState() }
    }

    private fun endSession(silently: Boolean) {
        val a = session ?: return
        if (a.provider == SpeechProvider.SARVAM) { a.done = true; a.jobs.forEach { it.cancel() }; sarvam.cancel(); session = null; _state.value = SpeechInputState() }
        else finish(a)
        if (!silently) channel.trySend(SpeechInputEvent.Cancelled)
    }

    override fun stop() {
        val a = session ?: return
        if (a.done || _state.value.phase == SpeechPhase.PROCESSING) return
        _state.value = _state.value.copy(phase = SpeechPhase.PROCESSING, level = 0f)
        if (a.provider == SpeechProvider.SARVAM) {
            val request = lastRequest ?: return
            scope.launch { deliverSarvam(a, sarvam.finish(SarvamMapping.language(request.language), SarvamMapping.mode(request.language))) }
        } else {
            a.native?.stopListening()
            // Normally results arrive within a moment. If the service never answers, keep what was heard rather than losing it.
            a.jobs += scope.launch {
                delay(stopTimeoutMillis)
                if (session === a && !a.done) {
                    if (a.lastPartial.isNotBlank()) { finish(a); channel.trySend(SpeechInputEvent.Final(a.lastPartial, a.provider, a.detected, incomplete = true)) }
                    else failNative(a, SpeechError.NoMatch)
                }
            }
        }
    }

    private fun deliverSarvam(a: Active, r: AiResult<TranscriptionResult>) {
        if (session !== a || a.done) return
        a.done = true; a.jobs.forEach { it.cancel() }; session = null; _state.value = SpeechInputState()
        when (r) {
            is AiResult.Success -> channel.trySend(SpeechInputEvent.Final(r.value.text, SpeechProvider.SARVAM, r.value.languageCode))
            is AiResult.Failure -> channel.trySend(SpeechInputEvent.Failed(SpeechError.Sarvam(r.error), SpeechProvider.SARVAM, canRetry = r.error.retryable))
        }
    }

    override suspend fun retry(request: SpeechRequest) {
        if (session != null) return
        lastRequest = request
        val a = Active(++nextId, SpeechProvider.SARVAM)
        session = a
        _state.value = SpeechInputState(phase = SpeechPhase.PROCESSING, provider = SpeechProvider.SARVAM)
        deliverSarvam(a, sarvam.retry(SarvamMapping.language(request.language), SarvamMapping.mode(request.language)))
    }

    override fun cancel() { if (session != null) endSession(silently = false) }

    override fun discardPending() = sarvam.discard()

    override fun release() { endSession(silently = true); sarvam.discard() }
}

/** How a Daraza language choice maps onto Sarvam's `language_code` and `mode`. */
object SarvamMapping {
    /** Automatic, Hindi+English, and Hinglish let Sarvam auto-detect Hindi vs English across the utterance. */
    fun language(choice: String): String =
        if (choice == SpeechLanguageChoice.AUTO || choice == SpeechLanguageChoice.HINDI_ENGLISH || choice == SpeechLanguageChoice.HINGLISH) AiLanguages.AUTO_DETECT else choice

    /** Saaras's `codemix` mode keeps English words in Latin script and Hindi words in Devanagari. */
    fun mode(choice: String): String? =
        if (choice == SpeechLanguageChoice.HINDI_ENGLISH || choice == SpeechLanguageChoice.HINGLISH) "codemix" else null
}
