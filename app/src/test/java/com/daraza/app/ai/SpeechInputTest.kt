package com.daraza.app.ai

import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.daraza.app.ai.provider.AiError
import com.daraza.app.ai.provider.AiResult
import com.daraza.app.ai.provider.TranscriptionResult
import com.daraza.app.ai.speech.IntentSpec
import com.daraza.app.ai.speech.LanguageAvailability
import com.daraza.app.ai.speech.LanguageSupport
import com.daraza.app.ai.speech.LanguageSupportRules
import com.daraza.app.ai.speech.NativeCallbacks
import com.daraza.app.ai.speech.NativeSession
import com.daraza.app.ai.speech.NativeSpeechEngine
import com.daraza.app.ai.speech.ProviderSelection
import com.daraza.app.ai.speech.RecognitionPreference
import com.daraza.app.ai.speech.RecognizerIntentSpec
import com.daraza.app.ai.speech.SarvamMapping
import com.daraza.app.ai.speech.SarvamVoice
import com.daraza.app.ai.speech.SpeechCapabilities
import com.daraza.app.ai.speech.SpeechError
import com.daraza.app.ai.speech.SpeechErrors
import com.daraza.app.ai.speech.SpeechInputEvent
import com.daraza.app.ai.speech.SpeechInputManager
import com.daraza.app.ai.speech.SpeechLanguageChoice
import com.daraza.app.ai.speech.SpeechPhase
import com.daraza.app.ai.speech.SpeechProvider
import com.daraza.app.ai.speech.SpeechRequest
import com.daraza.app.ai.speech.StartResult
import com.daraza.app.ai.voice.RecordingState
import com.daraza.app.ai.voice.StartOutcome
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun caps(default: Boolean = true, onDevice: Boolean = true, sarvam: Boolean = false, sdk: Int = 34) = SpeechCapabilities(default, onDevice, sarvam, sdk)

class ProviderSelectionTest {
    private fun pick(pref: RecognitionPreference, c: SpeechCapabilities, fallback: Boolean = false) = ProviderSelection.choose(pref, c, fallback)
    private fun used(o: ProviderSelection.Outcome) = (o as ProviderSelection.Outcome.Use).choice

    @Test fun automaticUsesTheDeviceServiceFirst() {
        assertEquals(SpeechProvider.ANDROID_DEFAULT, used(pick(RecognitionPreference.AUTOMATIC, caps())).provider)
        assertEquals(SpeechProvider.ANDROID_ON_DEVICE, used(pick(RecognitionPreference.AUTOMATIC, caps(default = false))).provider)
    }

    @Test fun preferOnDeviceFallsBackToTheServiceAndSaysSo() {
        assertEquals(SpeechProvider.ANDROID_ON_DEVICE, used(pick(RecognitionPreference.PREFER_ON_DEVICE, caps())).provider)
        val c = used(pick(RecognitionPreference.PREFER_ON_DEVICE, caps(onDevice = false)))
        assertEquals(SpeechProvider.ANDROID_DEFAULT, c.provider); assertEquals(SpeechInputEvent.ProviderNote.Reason.ON_DEVICE_NOT_AVAILABLE, c.note)
    }

    @Test fun preferDeviceServiceFallsBackToOnDeviceAndSaysSo() {
        val c = used(pick(RecognitionPreference.PREFER_DEVICE_SERVICE, caps(default = false)))
        assertEquals(SpeechProvider.ANDROID_ON_DEVICE, c.provider); assertEquals(SpeechInputEvent.ProviderNote.Reason.DEVICE_SERVICE_NOT_AVAILABLE, c.note)
    }

    @Test fun sarvamIsNeverChosenBySurprise() {
        // no native recognition at all, a key is saved, but the user has not allowed the fallback: refuse, do not upload audio
        for (p in listOf(RecognitionPreference.AUTOMATIC, RecognitionPreference.PREFER_ON_DEVICE, RecognitionPreference.PREFER_DEVICE_SERVICE)) {
            assertEquals(SpeechError.ServiceUnavailable, (pick(p, caps(default = false, onDevice = false, sarvam = true)) as ProviderSelection.Outcome.Refuse).error)
        }
        // with the clearly-labelled fallback switched on AND a key, it is used
        assertEquals(SpeechProvider.SARVAM, used(pick(RecognitionPreference.AUTOMATIC, caps(default = false, onDevice = false, sarvam = true), fallback = true)).provider)
        // fallback allowed but no key: still refused
        assertTrue(pick(RecognitionPreference.AUTOMATIC, caps(default = false, onDevice = false), fallback = true) is ProviderSelection.Outcome.Refuse)
        // working native recognition is always preferred over the fallback
        assertEquals(SpeechProvider.ANDROID_DEFAULT, used(pick(RecognitionPreference.AUTOMATIC, caps(sarvam = true), fallback = true)).provider)
    }

    @Test fun choosingSarvamNeedsAKeyAndNeverFallsBackQuietly() {
        assertEquals(SpeechProvider.SARVAM, used(pick(RecognitionPreference.SARVAM, caps(sarvam = true))).provider)
        assertEquals(SpeechError.SarvamNotConfigured, (pick(RecognitionPreference.SARVAM, caps(sarvam = false)) as ProviderSelection.Outcome.Refuse).error)
    }
}

class RecognizerIntentSpecTest {
    private fun spec(
        lang: String,
        sdk: Int,
        onDevice: Boolean = false,
        replyLanguage: String = "en-IN",
        borrowerHints: List<String> = emptyList(),
        preferredScriptTag: String? = null,
    ) = RecognizerIntentSpec.build(lang, onDevice, sdk, "com.daraza.app", replyLanguage, borrowerHints, preferredScriptTag)

    @Test fun borrowerHintsAreAddedToApi33BiasingStrings() {
        @Suppress("UNCHECKED_CAST")
        val hints = spec("hinglish", 33, borrowerHints = listOf("Laxmi", "Puja", "Laxmi")).get(RecognizerIntent.EXTRA_BIASING_STRINGS) as List<String>
        assertTrue("Laxmi" in hints)
        assertTrue("Puja" in hints)
        assertTrue("rupaye" in hints)
    }

    @Test fun everyRequestAsksForPartialResultsAndFreeFormSpeech() {
        for (sdk in listOf(26, 31, 33, 34, 35)) {
            val s = spec("hi-IN", sdk)
            assertEquals(true, s[RecognizerIntent.EXTRA_PARTIAL_RESULTS]); assertEquals(RecognizerIntent.LANGUAGE_MODEL_FREE_FORM, s[RecognizerIntent.EXTRA_LANGUAGE_MODEL])
            assertEquals("com.daraza.app", s[RecognizerIntent.EXTRA_CALLING_PACKAGE])
        }
    }

    @Test fun newerExtrasAreOnlySentWhereAndroidDefinesThem() {
        assertFalse(spec("hinglish", 26).has(RecognizerIntent.EXTRA_BIASING_STRINGS)); assertFalse(spec("hinglish", 32).has(RecognizerIntent.EXTRA_BIASING_STRINGS))
        assertTrue(spec("hinglish", 33).has(RecognizerIntent.EXTRA_BIASING_STRINGS))
        assertEquals(false, spec("hinglish", 33)[RecognizerIntent.EXTRA_MASK_OFFENSIVE_WORDS]) // a name must never be starred out
        assertFalse(spec("hinglish", 33).has(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION)); assertFalse(spec("hinglish", 33).has(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH))
        assertTrue(spec("hinglish", 34).has(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION)); assertTrue(spec("hinglish", 34).has(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH))
    }

    @Test fun theUntunedApi35ExtrasAreNeverSet() {
        for (sdk in listOf(34, 35, 36, 37)) for (lang in listOf("unknown", "hinglish")) {
            assertFalse(spec(lang, sdk).has(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_MAX_SWITCHES)); assertFalse(spec(lang, sdk).has(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_INITIAL_ACTIVE_DURATION_TIME_MILLIS))
        }
    }

    @Test fun hinglishFollowsReplyLanguageScriptAndAutomaticLeavesTheLanguageToTheService() {
        val hiEnEnglish = spec("hi-en", 34, replyLanguage = "en-IN")
        assertEquals("en-IN", hiEnEnglish[RecognizerIntent.EXTRA_LANGUAGE]); assertEquals(arrayListOf("en-IN", "hi-IN"), hiEnEnglish[RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES])
        val hiEnEnglishToggled = spec("hi-en", 33, replyLanguage = "en-IN", preferredScriptTag = "hi-IN")
        assertEquals("hi-IN", hiEnEnglishToggled[RecognizerIntent.EXTRA_LANGUAGE])
        val hiEnHindi = spec("hi-en", 34, replyLanguage = "hi-IN")
        assertEquals("hi-IN", hiEnHindi[RecognizerIntent.EXTRA_LANGUAGE]); assertEquals(arrayListOf("hi-IN", "en-IN"), hiEnHindi[RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES])
        val hEn = spec("hinglish", 34, replyLanguage = "en-IN")
        assertEquals("en-IN", hEn[RecognizerIntent.EXTRA_LANGUAGE]); assertEquals(arrayListOf("en-IN", "hi-IN"), hEn[RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES])
        val hHi = spec("hinglish", 34, replyLanguage = "hi-IN")
        assertEquals("hi-IN", hHi[RecognizerIntent.EXTRA_LANGUAGE]); assertEquals(arrayListOf("hi-IN", "en-IN"), hHi[RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES])
        val a = spec("unknown", 34)
        assertFalse(a.has(RecognizerIntent.EXTRA_LANGUAGE)); assertEquals(arrayListOf("hi-IN", "en-IN", "bn-IN", "as-IN"), a[RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES])
    }

    @Test fun aChosenLanguageIsFixedWithNoDetectionOrSwitching() {
        val s = spec("bn-IN", 35)
        assertEquals("bn-IN", s[RecognizerIntent.EXTRA_LANGUAGE]); assertEquals("bn-IN", s[RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE])
        assertFalse(s.has(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION)); assertFalse(s.has(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH))
    }

    @Test fun onDeviceAsksForOfflineAndTheVocabularyCoversMoneyTalk() {
        assertEquals(true, spec("en-IN", 31, onDevice = true)[RecognizerIntent.EXTRA_PREFER_OFFLINE]); assertFalse(spec("en-IN", 31).has(RecognizerIntent.EXTRA_PREFER_OFFLINE))
        @Suppress("UNCHECKED_CAST") val hints = spec("hinglish", 33)[RecognizerIntent.EXTRA_BIASING_STRINGS] as List<String>
        for (w in listOf("rupaye", "udhaar", "jama", "baaki", "wapas", "byaj", "byaaj", "interest", "principal", "repayment", "loan", "monthly", "borrower", "outstanding")) assertTrue(w, w in hints)
    }

    @Test fun languageChoicesAreValidated() {
        assertTrue(listOf("unknown", "hi-en", "hinglish", "hi-IN", "en-IN", "bn-IN", "as-IN").all(SpeechLanguageChoice::isValid)); assertFalse(SpeechLanguageChoice.isValid("fr-FR"))
    }
}

class SpeechErrorsTest {
    @Test fun everyAndroidErrorCodeHasAUsefulMeaning() {
        val expected = mapOf(
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT to SpeechError.Network, SpeechRecognizer.ERROR_NETWORK to SpeechError.Network, SpeechRecognizer.ERROR_AUDIO to SpeechError.Audio,
            SpeechRecognizer.ERROR_SERVER to SpeechError.Server, SpeechRecognizer.ERROR_CLIENT to SpeechError.Client, SpeechRecognizer.ERROR_SPEECH_TIMEOUT to SpeechError.SpeechTimeout,
            SpeechRecognizer.ERROR_NO_MATCH to SpeechError.NoMatch, SpeechRecognizer.ERROR_RECOGNIZER_BUSY to SpeechError.Busy, SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS to SpeechError.PermissionDenied,
            SpeechRecognizer.ERROR_TOO_MANY_REQUESTS to SpeechError.TooManyRequests, SpeechRecognizer.ERROR_SERVER_DISCONNECTED to SpeechError.ServiceDisconnected,
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED to SpeechError.LanguageNotSupported, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE to SpeechError.LanguageUnavailable,
        )
        expected.forEach { (code, err) -> assertEquals("code $code", err, SpeechErrors.fromNative(code)) }
        assertEquals(SpeechError.Unknown(999), SpeechErrors.fromNative(999))
    }

    @Test fun languageAvailabilityIsHonestAboutWhatIsKnown() {
        assertEquals(LanguageAvailability.UNKNOWN, LanguageSupportRules.availability(SpeechProvider.ANDROID_DEFAULT, "hi-IN", null))
        val s = LanguageSupport(online = setOf("en-IN", "hi-IN"), installedOnDevice = setOf("en-IN"), supportedOnDevice = setOf("en-IN", "hi-IN"), pendingOnDevice = emptySet())
        assertEquals(LanguageAvailability.AVAILABLE, LanguageSupportRules.availability(SpeechProvider.ANDROID_DEFAULT, "hi-IN", s))
        assertEquals(LanguageAvailability.UNSUPPORTED, LanguageSupportRules.availability(SpeechProvider.ANDROID_DEFAULT, "as-IN", s))
        assertEquals(LanguageAvailability.INSTALLED_ON_DEVICE, LanguageSupportRules.availability(SpeechProvider.ANDROID_ON_DEVICE, "en-IN", s))
        assertEquals(LanguageAvailability.DOWNLOADABLE, LanguageSupportRules.availability(SpeechProvider.ANDROID_ON_DEVICE, "hi-IN", s))
        assertEquals(LanguageAvailability.UNSUPPORTED, LanguageSupportRules.availability(SpeechProvider.ANDROID_ON_DEVICE, "bn-IN", s))
    }

    @Test fun sarvamMapsHinglishToCodemix() {
        assertEquals("unknown", SarvamMapping.language("hinglish")); assertEquals("codemix", SarvamMapping.mode("hinglish"))
        assertEquals("unknown", SarvamMapping.language("unknown")); assertNull(SarvamMapping.mode("unknown"))
        assertEquals("bn-IN", SarvamMapping.language("bn-IN")); assertNull(SarvamMapping.mode("bn-IN"))
    }
}

// ------------------------------------------------------------------------------------------------ the manager

private class FakeSession(val engine: FakeEngine, val provider: SpeechProvider, val callbacks: NativeCallbacks) : NativeSession {
    var started: IntentSpec? = null; var stopped = 0; var cancelled = 0; var destroyed = 0
    override fun start(spec: IntentSpec) { started = spec }
    override fun stopListening() { stopped++ }
    override fun cancel() { cancelled++ }
    override fun destroy() { if (destroyed++ == 0) engine.live-- }
}

private class FakeEngine : NativeSpeechEngine {
    var default = true; var onDevice = true; var permission = true; var failToOpen = false
    val sessions = mutableListOf<FakeSession>(); var live = 0; var maxLive = 0
    override fun defaultAvailable() = default
    override fun onDeviceAvailable() = onDevice
    override fun hasMicrophonePermission() = permission
    override fun open(provider: SpeechProvider, callbacks: NativeCallbacks): NativeSession? {
        if (failToOpen) return null
        return FakeSession(this, provider, callbacks).also { sessions += it; live++; maxLive = maxOf(maxLive, live) }
    }
    override suspend fun probeSupport(provider: SpeechProvider, languageTag: String): LanguageSupport? = null
    override fun triggerModelDownload(languageTag: String) = true
    val current get() = sessions.last()
}

private class FakeSarvam(var configured: Boolean = true) : SarvamVoice {
    override suspend fun configured() = configured
    var permission = true; var startOutcome = StartOutcome.Started
    val _state = MutableStateFlow<RecordingState>(RecordingState.Idle)
    override val state: StateFlow<RecordingState> = _state
    var result: AiResult<TranscriptionResult> = AiResult.Success(TranscriptionResult("namaste", "hi-IN", 0.9))
    var finishArgs: Pair<String, String?>? = null; var cancels = 0; var discards = 0; var retries = 0
    override fun hasPermission() = permission
    override fun start(): StartOutcome { if (startOutcome == StartOutcome.Started) _state.value = RecordingState.Recording(1_000, 0.4f); return startOutcome }
    override suspend fun finish(language: String, mode: String?): AiResult<TranscriptionResult> { finishArgs = language to mode; _state.value = RecordingState.Idle; return result }
    override suspend fun retry(language: String, mode: String?): AiResult<TranscriptionResult> { retries++; finishArgs = language to mode; return result }
    override fun cancel() { cancels++; _state.value = RecordingState.Idle }
    override fun discard() { discards++ }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SpeechInputManagerTest {
    private val request = SpeechRequest("hinglish", RecognitionPreference.AUTOMATIC, allowSarvamFallback = false)

    private class Rig(scope: kotlinx.coroutines.CoroutineScope, sdk: Int = 34) {
        val engine = FakeEngine(); val sarvam = FakeSarvam()
        val mgr = SpeechInputManager(engine, sarvam, sdk, "com.daraza.app", scope, startTimeoutMillis = 6_000, stopTimeoutMillis = 8_000, maxListenMillis = 60_000)
        val events = mutableListOf<SpeechInputEvent>()
    }

    private fun TestScope.rig(sdk: Int = 34) = Rig(backgroundScope, sdk).also { r -> backgroundScope.launch { r.mgr.events.collect { r.events += it } } }

    private fun Rig.session() = engine.current.callbacks

    @Test fun aNormalSessionPreservesTheTextExactlyAndReleasesTheMicrophone() = runTest {
        val r = rig()
        assertEquals(StartResult.Started, r.mgr.start(request)); runCurrent()
        assertEquals(SpeechPhase.INITIALIZING, r.mgr.state.value.phase) // NOT listening yet: no recording indicator
        r.session().onReady(); assertEquals(SpeechPhase.LISTENING, r.mgr.state.value.phase)
        r.session().onPartial("Rahul ko"); r.session().onPartial("Rahul ko five thousand")
        assertEquals("Rahul ko five thousand", r.mgr.state.value.partial)
        r.session().onEndOfSpeech(); assertEquals(SpeechPhase.PROCESSING, r.mgr.state.value.phase)
        assertTrue(r.events.isEmpty()) // partial results never become a submission
        r.session().onResults(listOf("Rahul ko five thousand रुपये diye", "Rahul ko five thousand rupaye diye"), "hi-IN"); runCurrent()
        val f = r.events.single() as SpeechInputEvent.Final
        assertEquals("Rahul ko five thousand रुपये diye", f.text) // mixed script kept exactly as heard: no translation, no transliteration
        assertEquals(listOf("Rahul ko five thousand rupaye diye"), f.alternatives); assertEquals("hi-IN", f.language); assertFalse(f.incomplete)
        assertEquals(SpeechPhase.IDLE, r.mgr.state.value.phase); assertEquals(1, r.engine.current.destroyed); assertEquals(0, r.engine.live)
    }

    @Test fun theRecognizerGetsTheLanguageExtrasForTheRunningAndroidVersion() = runTest {
        val r = rig(sdk = 34); r.mgr.start(request.copy(language = "hinglish", replyLanguage = "en-IN"))
        val spec = r.engine.current.started!!
        assertEquals("en-IN", spec[RecognizerIntent.EXTRA_LANGUAGE]); assertTrue(spec.has(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH))
        r.mgr.start(request.copy(language = "hinglish", replyLanguage = "hi-IN"))
        assertEquals("hi-IN", r.engine.current.started!![RecognizerIntent.EXTRA_LANGUAGE])
        val old = rig(sdk = 30); old.mgr.start(request); assertFalse(old.engine.current.started!!.has(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH))
        r.mgr.release(); old.mgr.release()
    }

    @Test fun onDeviceIsRequestedOnlyWhenChosenAndAvailable() = runTest {
        val r = rig()
        r.mgr.start(request.copy(preference = RecognitionPreference.PREFER_ON_DEVICE)); runCurrent()
        assertEquals(SpeechProvider.ANDROID_ON_DEVICE, r.engine.current.provider); assertEquals(true, r.engine.current.started!![RecognizerIntent.EXTRA_PREFER_OFFLINE]); r.mgr.release()
        val none = rig(); none.engine.onDevice = false
        none.mgr.start(request.copy(preference = RecognitionPreference.PREFER_ON_DEVICE)); runCurrent()
        assertEquals(SpeechProvider.ANDROID_DEFAULT, none.engine.current.provider)
        assertEquals(SpeechInputEvent.ProviderNote(SpeechProvider.ANDROID_DEFAULT, SpeechInputEvent.ProviderNote.Reason.ON_DEVICE_NOT_AVAILABLE), none.events.single()); none.mgr.release()
    }

    @Test fun duplicateAndLateCallbacksAreIgnored() = runTest {
        val r = rig(); r.mgr.start(request); r.session().onReady()
        val cb = r.session()
        cb.onResults(listOf("one"), null); cb.onResults(listOf("one"), null); cb.onError(SpeechRecognizer.ERROR_NO_MATCH); cb.onPartial("late"); cb.onEndOfSpeech(); runCurrent()
        assertEquals(1, r.events.size); assertEquals(SpeechPhase.IDLE, r.mgr.state.value.phase)
    }

    @Test fun cancelStopsEverythingAndDeliversNothing() = runTest {
        val r = rig(); r.mgr.start(request); r.session().onReady(); r.session().onPartial("half a sentence")
        val cb = r.session()
        r.mgr.cancel(); cb.onResults(listOf("too late"), null); runCurrent()
        assertEquals(listOf<SpeechInputEvent>(SpeechInputEvent.Cancelled), r.events); assertEquals(0, r.engine.live); assertEquals(SpeechPhase.IDLE, r.mgr.state.value.phase)
        assertEquals("", r.mgr.state.value.partial)
    }

    @Test fun startingAgainNeverLeavesTwoRecognizersOpen() = runTest {
        val r = rig(); repeat(4) { r.mgr.start(request) }
        assertEquals(1, r.engine.maxLive); assertEquals(1, r.engine.live); r.mgr.release(); assertEquals(0, r.engine.live)
    }

    @Test fun errorsKeepWhatWasHeardInsteadOfDroppingIt() = runTest {
        val r = rig(); r.mgr.start(request); r.session().onReady(); r.session().onPartial("Suresh ne teen hazaar")
        r.session().onError(SpeechRecognizer.ERROR_NETWORK); runCurrent()
        val f = r.events.single() as SpeechInputEvent.Failed
        assertEquals(SpeechError.Network, f.error); assertEquals("Suresh ne teen hazaar", f.heardSoFar); assertTrue(f.canRetry); assertEquals(0, r.engine.live)
    }

    @Test fun eachNativeFailureBecomesAClearEvent() = runTest {
        for ((code, err) in listOf(SpeechRecognizer.ERROR_NO_MATCH to SpeechError.NoMatch, SpeechRecognizer.ERROR_SPEECH_TIMEOUT to SpeechError.SpeechTimeout, SpeechRecognizer.ERROR_RECOGNIZER_BUSY to SpeechError.Busy,
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS to SpeechError.PermissionDenied, SpeechRecognizer.ERROR_SERVER_DISCONNECTED to SpeechError.ServiceDisconnected, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE to SpeechError.LanguageUnavailable)) {
            val r = rig(); r.mgr.start(request); r.session().onError(code); runCurrent()
            assertEquals(err, (r.events.single() as SpeechInputEvent.Failed).error); assertEquals(0, r.engine.live)
        }
    }

    @Test fun stopWaitsForResultsThenFallsBackToWhatWasHeard() = runTest {
        val r = rig(); r.mgr.start(request); r.session().onReady(); r.session().onPartial("Aaj ten thousand ka loan")
        r.mgr.stop(); assertEquals(1, r.engine.current.stopped); assertEquals(SpeechPhase.PROCESSING, r.mgr.state.value.phase)
        advanceTimeBy(8_001); runCurrent()
        val f = r.events.single() as SpeechInputEvent.Final
        assertEquals("Aaj ten thousand ka loan", f.text); assertTrue(f.incomplete); assertEquals(0, r.engine.live)
        val empty = rig(); empty.mgr.start(request); empty.session().onReady(); empty.mgr.stop(); advanceTimeBy(8_001); runCurrent()
        assertEquals(SpeechError.NoMatch, (empty.events.single() as SpeechInputEvent.Failed).error)
    }

    @Test fun aServiceThatNeverBecomesReadyIsGivenUpOn() = runTest {
        val r = rig(); r.mgr.start(request); advanceTimeBy(6_001); runCurrent()
        assertEquals(SpeechError.ServiceUnavailable, (r.events.single() as SpeechInputEvent.Failed).error); assertEquals(0, r.engine.live)
    }

    @Test fun listeningStopsByItselfAfterTheLimit() = runTest {
        val r = rig(); var now = 0L; r.mgr.useClock { now }
        r.mgr.start(request); r.session().onReady()
        now = 61_000; advanceTimeBy(300); runCurrent()
        assertEquals(1, r.engine.current.stopped)
        r.session().onResults(listOf("long speech"), null); runCurrent(); assertEquals("long speech", (r.events.single() as SpeechInputEvent.Final).text)
    }

    @Test fun elapsedTimeIsReportedWhileListening() = runTest {
        val r = rig(); var now = 1_000L; r.mgr.useClock { now }
        r.mgr.start(request); r.session().onReady(); now = 4_000; advanceTimeBy(300)
        assertEquals(3_000, r.mgr.state.value.elapsedMillis); r.mgr.release()
    }

    @Test fun missingPermissionAndMissingServicesNeverCrash() = runTest {
        val r = rig(); r.engine.permission = false
        assertEquals(StartResult.NeedsPermission, r.mgr.start(request)); assertTrue(r.engine.sessions.isEmpty())
        r.engine.permission = true; r.engine.failToOpen = true
        assertEquals(StartResult.Unavailable(SpeechError.ServiceUnavailable), r.mgr.start(request))
        val none = rig(); none.engine.default = false; none.engine.onDevice = false
        assertEquals(StartResult.Unavailable(SpeechError.ServiceUnavailable), none.mgr.start(request)) // a phone with no recognition service
        val od = rig(); od.engine.failToOpen = true
        assertEquals(StartResult.Unavailable(SpeechError.OnDeviceUnavailable), od.mgr.start(request.copy(preference = RecognitionPreference.PREFER_ON_DEVICE)))
        assertEquals(SpeechPhase.IDLE, r.mgr.state.value.phase)
    }

    @Test fun anUnsupportedLanguageSwitchesToSarvamOnlyWhenAllowedAndSaysSo() = runTest {
        val off = rig(); off.mgr.start(request.copy(language = "as-IN")); off.session().onError(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED); runCurrent()
        assertEquals(SpeechError.LanguageNotSupported, (off.events.single() as SpeechInputEvent.Failed).error); assertTrue(off.sarvam.finishArgs == null)

        val on = rig(); on.mgr.start(request.copy(language = "as-IN", allowSarvamFallback = true)); on.session().onError(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED); runCurrent()
        assertEquals(SpeechInputEvent.ProviderNote(SpeechProvider.SARVAM, SpeechInputEvent.ProviderNote.Reason.LANGUAGE_NOT_SUPPORTED_NATIVELY), on.events.single())
        assertEquals(SpeechProvider.SARVAM, on.mgr.state.value.provider); assertEquals(SpeechPhase.LISTENING, on.mgr.state.value.phase); assertEquals(0, on.engine.live)
        on.mgr.release()
    }

    // ---------------------------------------------------------------- Sarvam path

    @Test fun sarvamRecordsThenTranscribesWithTheRightLanguageAndMode() = runTest {
        val r = rig(); r.mgr.start(request.copy(preference = RecognitionPreference.SARVAM)); runCurrent()
        assertEquals(SpeechProvider.SARVAM, r.mgr.state.value.provider); assertEquals(SpeechPhase.LISTENING, r.mgr.state.value.phase); assertTrue(r.engine.sessions.isEmpty())
        r.mgr.stop(); runCurrent()
        assertEquals("unknown" to "codemix", r.sarvam.finishArgs)
        val f = r.events.single() as SpeechInputEvent.Final
        assertEquals("namaste", f.text); assertEquals(SpeechProvider.SARVAM, f.provider); assertEquals(SpeechPhase.IDLE, r.mgr.state.value.phase)
        assertEquals("unknown", com.daraza.app.ai.speech.SarvamMapping.language("hi-en"))
        assertEquals("codemix", com.daraza.app.ai.speech.SarvamMapping.mode("hi-en"))
    }

    @Test fun sarvamFailuresAreReportedAndRetryable() = runTest {
        val r = rig(); r.sarvam.result = AiResult.Failure(AiError.Network)
        r.mgr.start(request.copy(preference = RecognitionPreference.SARVAM)); r.mgr.stop(); runCurrent()
        val f = r.events.single() as SpeechInputEvent.Failed
        assertEquals(SpeechError.Sarvam(AiError.Network), f.error); assertTrue(f.canRetry)
        r.sarvam.result = AiResult.Success(TranscriptionResult("ab dobara", "hi-IN", null)); r.mgr.retry(request.copy(preference = RecognitionPreference.SARVAM)); runCurrent()
        assertEquals("ab dobara", (r.events.last() as SpeechInputEvent.Final).text); assertEquals(1, r.sarvam.retries)
    }

    @Test fun sarvamRecorderStoppingItselfAtTheLimitCarriesOn() = runTest {
        val r = rig(); r.mgr.start(request.copy(preference = RecognitionPreference.SARVAM)); runCurrent()
        r.sarvam._state.value = RecordingState.Idle; runCurrent()
        assertEquals("unknown" to "codemix", r.sarvam.finishArgs); assertTrue(r.events.single() is SpeechInputEvent.Final)
    }

    @Test fun sarvamPermissionKeyAndCancel() = runTest {
        val r = rig(); r.sarvam.permission = false
        assertEquals(StartResult.NeedsPermission, r.mgr.start(request.copy(preference = RecognitionPreference.SARVAM)))
        r.sarvam.permission = true; r.sarvam.configured = false
        assertEquals(StartResult.Unavailable(SpeechError.SarvamNotConfigured), r.mgr.start(request.copy(preference = RecognitionPreference.SARVAM)))
        r.sarvam.configured = true; r.mgr.start(request.copy(preference = RecognitionPreference.SARVAM)); r.mgr.cancel(); runCurrent()
        assertEquals(1, r.sarvam.cancels); assertEquals(SpeechPhase.IDLE, r.mgr.state.value.phase); assertEquals(listOf<SpeechInputEvent>(SpeechInputEvent.Cancelled), r.events)
    }

    @Test fun releaseFreesEverything() = runTest {
        val r = rig(); r.mgr.start(request); r.session().onReady(); r.mgr.release()
        assertEquals(0, r.engine.live); assertEquals(SpeechPhase.IDLE, r.mgr.state.value.phase); assertTrue(r.sarvam.discards >= 1)
    }
}
