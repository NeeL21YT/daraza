package com.daraza.app.ai.speech

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** What a recognition service says it supports for languages, from `checkRecognitionSupport` (API 33+). */
data class LanguageSupport(
    val online: Set<String>,
    val installedOnDevice: Set<String>,
    val supportedOnDevice: Set<String>,
    val pendingOnDevice: Set<String>,
)

enum class LanguageAvailability { AVAILABLE, INSTALLED_ON_DEVICE, DOWNLOADABLE, UNKNOWN, UNSUPPORTED }

object LanguageSupportRules {
    private fun Set<String>.has(tag: String) = any { it.equals(tag, true) || it.substringBefore('-').equals(tag.substringBefore('-'), true) && it.length <= 2 }

    /**
     * What we can honestly say about one language for one provider. With no support information (older Android, or a service that
     * would not answer) the answer is UNKNOWN: shown with a plain warning, never hidden and never promised.
     */
    fun availability(provider: SpeechProvider, tag: String, s: LanguageSupport?): LanguageAvailability {
        if (s == null) return LanguageAvailability.UNKNOWN
        return when (provider) {
            SpeechProvider.ANDROID_DEFAULT -> if (s.online.has(tag) || s.installedOnDevice.has(tag)) LanguageAvailability.AVAILABLE else LanguageAvailability.UNSUPPORTED
            SpeechProvider.ANDROID_ON_DEVICE -> when {
                s.installedOnDevice.has(tag) -> LanguageAvailability.INSTALLED_ON_DEVICE
                s.supportedOnDevice.has(tag) || s.pendingOnDevice.has(tag) -> LanguageAvailability.DOWNLOADABLE
                else -> LanguageAvailability.UNSUPPORTED
            }
            SpeechProvider.SARVAM -> LanguageAvailability.AVAILABLE
        }
    }
}

interface NativeCallbacks {
    fun onReady()
    fun onBeginning()
    fun onLevel(level: Float)
    fun onEndOfSpeech()
    fun onPartial(text: String)
    fun onResults(texts: List<String>, detectedLanguage: String?)
    fun onError(code: Int)
    fun onLanguageDetected(tag: String)
}

interface NativeSession {
    fun start(spec: IntentSpec)
    fun stopListening()
    fun cancel()
    /** Releases the recognizer and with it the microphone. Always safe to call again. */
    fun destroy()
}

/** The Android speech-recognition service, behind an interface so the session logic can be tested without one. */
interface NativeSpeechEngine {
    fun defaultAvailable(): Boolean
    fun onDeviceAvailable(): Boolean
    fun hasMicrophonePermission(): Boolean
    /** Creates ONE recognizer, or null if the phone cannot. */
    fun open(provider: SpeechProvider, callbacks: NativeCallbacks): NativeSession?
    suspend fun probeSupport(provider: SpeechProvider, languageTag: String): LanguageSupport?
    fun triggerModelDownload(languageTag: String): Boolean
}

/**
 * The public `android.speech.SpeechRecognizer` API. Nothing here reaches into any app's private recognition engine: the phone's
 * installed recognition service decides what is possible. Every method must be called on the main thread, as Android requires.
 */
class AndroidSpeechEngine(context: Context) : NativeSpeechEngine {
    private val appContext = context.applicationContext
    private val sdk = Build.VERSION.SDK_INT
    private val main = Handler(Looper.getMainLooper())

    override fun defaultAvailable(): Boolean = try { SpeechRecognizer.isRecognitionAvailable(appContext) } catch (_: Exception) { false }

    override fun onDeviceAvailable(): Boolean = Build.VERSION.SDK_INT >= 31 && onDeviceAvailable31()

    @RequiresApi(31)
    private fun onDeviceAvailable31(): Boolean = try { SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext) } catch (_: Exception) { false }

    override fun hasMicrophonePermission(): Boolean = ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun create(provider: SpeechProvider): SpeechRecognizer? = try {
        when (provider) {
            SpeechProvider.ANDROID_ON_DEVICE -> if (Build.VERSION.SDK_INT >= 31) createOnDevice31() else null
            else -> SpeechRecognizer.createSpeechRecognizer(appContext)
        }
    } catch (_: Exception) {
        null // no recognition service installed: handled as "unavailable", never a crash
    }

    @RequiresApi(31)
    private fun createOnDevice31(): SpeechRecognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)

    override fun open(provider: SpeechProvider, callbacks: NativeCallbacks): NativeSession? {
        val recognizer = create(provider) ?: return null
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = callbacks.onReady()
            override fun onBeginningOfSpeech() = callbacks.onBeginning()
            override fun onRmsChanged(rmsdB: Float) = callbacks.onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = callbacks.onEndOfSpeech()
            override fun onError(error: Int) = callbacks.onError(error)
            override fun onResults(results: Bundle?) {
                val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                val detected = if (sdk >= 34) results?.getString(SpeechRecognizer.DETECTED_LANGUAGE) else null
                callbacks.onResults(list, detected)
            }
            override fun onPartialResults(partialResults: Bundle?) {
                partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let(callbacks::onPartial)
            }
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
            override fun onLanguageDetection(results: Bundle) {
                if (sdk >= 34) results.getString(SpeechRecognizer.DETECTED_LANGUAGE)?.let(callbacks::onLanguageDetected)
            }
        })
        return object : NativeSession {
            @Volatile private var destroyed = false
            override fun start(spec: IntentSpec) {
                if (!destroyed) recognizer.startListening(toIntent(spec))
            }
            override fun stopListening() { if (!destroyed) runCatching { recognizer.stopListening() } }
            override fun cancel() { if (!destroyed) runCatching { recognizer.cancel() } }
            override fun destroy() {
                if (destroyed) return
                destroyed = true
                runCatching { recognizer.setRecognitionListener(null) } // late callbacks can no longer reach us
                runCatching { recognizer.cancel() }
                runCatching { recognizer.destroy() }
            }
        }
    }

    private fun toIntent(spec: IntentSpec): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).also { i ->
        for ((k, v) in spec.extras) when (v) {
            is Boolean -> i.putExtra(k, v)
            is Int -> i.putExtra(k, v)
            is String -> i.putExtra(k, v)
            is ArrayList<*> -> @Suppress("UNCHECKED_CAST") i.putStringArrayListExtra(k, v as ArrayList<String>)
        }
    }

    override suspend fun probeSupport(provider: SpeechProvider, languageTag: String): LanguageSupport? {
        if (Build.VERSION.SDK_INT < 33) return null
        return probe33(provider, languageTag)
    }

    @RequiresApi(33)
    private suspend fun probe33(provider: SpeechProvider, languageTag: String): LanguageSupport? = withTimeoutOrNull(4_000) {
        suspendCancellableCoroutine { cont ->
            main.post {
                val r = create(provider)
                if (r == null) { cont.resume(null); return@post }
                cont.invokeOnCancellation { main.post { runCatching { r.destroy() } } }
                try {
                    r.checkRecognitionSupport(
                        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag),
                        ContextCompat.getMainExecutor(appContext),
                        object : RecognitionSupportCallback {
                            override fun onSupportResult(recognitionSupport: RecognitionSupport) {
                                runCatching { r.destroy() }
                                if (cont.isActive) cont.resume(LanguageSupport(recognitionSupport.onlineLanguages.toSet(), recognitionSupport.installedOnDeviceLanguages.toSet(), recognitionSupport.supportedOnDeviceLanguages.toSet(), recognitionSupport.pendingOnDeviceLanguages.toSet()))
                            }
                            override fun onError(error: Int) { runCatching { r.destroy() }; if (cont.isActive) cont.resume(null) }
                        },
                    )
                } catch (_: Exception) { runCatching { r.destroy() }; if (cont.isActive) cont.resume(null) }
            }
        }
    }

    override fun triggerModelDownload(languageTag: String): Boolean = Build.VERSION.SDK_INT >= 33 && download33(languageTag)

    @RequiresApi(33)
    private fun download33(languageTag: String): Boolean {
        val r = create(SpeechProvider.ANDROID_ON_DEVICE) ?: return false
        return try {
            r.triggerModelDownload(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag))
            main.postDelayed({ runCatching { r.destroy() } }, 3_000)
            true
        } catch (_: Exception) { runCatching { r.destroy() }; false }
    }
}
