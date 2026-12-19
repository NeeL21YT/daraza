package com.daraza.app.ai

import android.Manifest
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.daraza.app.ai.speech.AndroidSpeechEngine
import com.daraza.app.ai.speech.RecognitionPreference
import com.daraza.app.ai.speech.SarvamVoice
import com.daraza.app.ai.speech.SpeechInputEvent
import com.daraza.app.ai.speech.SpeechInputManager
import com.daraza.app.ai.speech.SpeechPhase
import com.daraza.app.ai.speech.SpeechProvider
import com.daraza.app.ai.speech.SpeechRequest
import com.daraza.app.ai.speech.StartResult
import com.daraza.app.ai.voice.RecordingState
import com.daraza.app.ai.voice.StartOutcome
import com.daraza.app.ai.provider.AiError
import com.daraza.app.ai.provider.AiResult
import com.daraza.app.ai.provider.TranscriptionResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Talks to whatever speech-recognition service THIS phone really has (no fakes). It cannot speak into the microphone, so it
 * proves integration and lifecycle (capability detection, starting, cancelling, releasing, error classification), not recognition
 * accuracy. Results are written to logcat under the tag DarazaSpeech so devices can be compared.
 */
@RunWith(AndroidJUnit4::class)
class NativeSpeechDeviceTest {
    @get:Rule val mic: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO)
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = AndroidSpeechEngine(context)

    private class NoSarvam : SarvamVoice {
        override suspend fun configured() = false
        override fun hasPermission() = true
        override fun start() = StartOutcome.Started
        override val state: StateFlow<RecordingState> = MutableStateFlow(RecordingState.Idle)
        override suspend fun finish(language: String, mode: String?): AiResult<TranscriptionResult> = AiResult.Failure(AiError.NotConfigured)
        override suspend fun retry(language: String, mode: String?): AiResult<TranscriptionResult> = AiResult.Failure(AiError.NotConfigured)
        override fun cancel() = Unit
        override fun discard() = Unit
    }

    private fun log(msg: String) = Log.i("DarazaSpeech", "[${Build.MODEL} / Android ${Build.VERSION.SDK_INT}] $msg")

    @Test fun capabilitiesAreReportedWithoutCrashing() {
        log("recognitionService=${engine.defaultAvailable()} onDevice=${engine.onDeviceAvailable()} micPermission=${engine.hasMicrophonePermission()}")
        assertTrue(engine.hasMicrophonePermission())
        if (Build.VERSION.SDK_INT < 31) assertEquals(false, engine.onDeviceAvailable()) // on-device recognition does not exist before API 31
    }

    @Test fun languageSupportIsProbedOrHonestlyUnknown() {
        val started = System.currentTimeMillis()
        val default = runBlocking { engine.probeSupport(SpeechProvider.ANDROID_DEFAULT, "hi-IN") }
        val onDevice = runBlocking { engine.probeSupport(SpeechProvider.ANDROID_ON_DEVICE, "hi-IN") }
        log("probe took ${System.currentTimeMillis() - started} ms; default=${default?.let { "online=${it.online.size} installed=${it.installedOnDevice}" }} onDevice=${onDevice?.let { "supported=${it.supportedOnDevice} installed=${it.installedOnDevice} pending=${it.pendingOnDevice}" }}")
        assertTrue("probing must never hang", System.currentTimeMillis() - started < 12_000)
        if (Build.VERSION.SDK_INT < 33) { assertEquals(null, default); assertEquals(null, onDevice) }
    }

    @Test fun aRealSessionStartsThenCancelsAndReleasesTheMicrophone() {
        assumeTrue("no speech recognition service on this device", engine.defaultAvailable() || engine.onDeviceAvailable())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val mgr = SpeechInputManager(engine, NoSarvam(), Build.VERSION.SDK_INT, context.packageName, scope)
        val events = java.util.Collections.synchronizedList(mutableListOf<SpeechInputEvent>())
        val phases = java.util.Collections.synchronizedList(mutableListOf<SpeechPhase>())
        val request = SpeechRequest("hinglish", RecognitionPreference.AUTOMATIC, allowSarvamFallback = false)
        runBlocking(Dispatchers.Main) {
            scope.launch { mgr.events.collect { events += it } }
            scope.launch { mgr.state.collect { if (phases.lastOrNull() != it.phase) phases += it.phase } }
            val r = mgr.start(request)
            log("start -> $r")
            assertTrue(r == StartResult.Started || r is StartResult.Unavailable)
            if (r == StartResult.Started) {
                // wait until the service is listening, or it reports a classified failure (an emulator without a real microphone may)
                withTimeoutOrNull(9_000) { while (mgr.state.value.phase != SpeechPhase.LISTENING && events.none { it is SpeechInputEvent.Failed }) kotlinx.coroutines.delay(50) }
                log("phases=$phases events=${events.map { (it as? SpeechInputEvent.Failed)?.error ?: it::class.simpleName }}")
                mgr.cancel()
                withTimeoutOrNull(2_000) { while (mgr.state.value.phase != SpeechPhase.IDLE) kotlinx.coroutines.delay(20) }
            }
            assertEquals("the microphone must be released", SpeechPhase.IDLE, mgr.state.value.phase)
            assertTrue("nothing may be delivered as final text from a cancelled session", events.none { it is SpeechInputEvent.Final })
            mgr.release()
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }
}
