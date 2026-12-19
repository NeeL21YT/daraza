package com.daraza.app.ai.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.daraza.app.ai.provider.AudioResult
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Plays generated speech with MediaPlayer from a temporary file in the private cache, deleted as soon as playback ends.
 * Audio focus is requested so music pauses, and a loss of focus stops playback. Resources are released on every path.
 */
class MediaAudioPlayer(context: Context) : AudioPlayer {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    @Volatile private var player: MediaPlayer? = null
    @Volatile private var current: CompletableDeferred<Boolean>? = null
    private var focusRequest: AudioFocusRequest? = null

    override suspend fun play(audio: AudioResult): Boolean {
        stop()
        val file = File(appContext.cacheDir, "speech-${UUID.randomUUID()}.wav")
        return try {
            file.writeBytes(audio.bytes)
            val done = CompletableDeferred<Boolean>()
            current = done
            val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener { change -> if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) stop() }.build()
            focusRequest = focus
            audioManager.requestAudioFocus(focus)
            val mp = MediaPlayer()
            player = mp
            mp.setAudioAttributes(attrs)
            mp.setDataSource(file.absolutePath)
            mp.setOnCompletionListener { done.complete(true) }
            mp.setOnErrorListener { _, _, _ -> done.complete(false); true }
            mp.prepare()
            mp.start()
            // A safety net so a stuck player can never hold the assistant forever.
            withTimeoutOrNull(MAX_PLAY_MILLIS) { done.await() } ?: false
        } catch (_: Exception) {
            false
        } finally {
            release()
            file.delete()
        }
    }

    override fun stop() {
        current?.complete(false)
        release()
    }

    private fun release() {
        player?.let { try { it.stop() } catch (_: Exception) {}; it.release() }
        player = null
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null
    }

    private companion object { const val MAX_PLAY_MILLIS = 120_000L }
}

/** Android's built-in TextToSpeech. Initialised lazily and shut down with the screen. */
class AndroidDeviceSpeaker(context: Context) : DeviceSpeaker {
    private val appContext = context.applicationContext
    private val initMutex = Mutex()
    private var engine: TextToSpeech? = null
    private var ready: CompletableDeferred<Boolean>? = null
    @Volatile private var utterance: CompletableDeferred<Boolean>? = null
    @Volatile private var currentUtteranceId: String? = null
    @Volatile private var interrupted: Boolean = false

    override val wasInterrupted: Boolean get() = interrupted

    private suspend fun engine(): TextToSpeech? = initMutex.withLock {
        engine?.let { return if (ready?.await() == true) it else null }
        val deferred = CompletableDeferred<Boolean>()
        ready = deferred
        val tts = try {
            TextToSpeech(appContext) { status -> deferred.complete(status == TextToSpeech.SUCCESS) }
        } catch (_: Exception) {
            deferred.complete(false)
            null
        }
        if (tts == null) { ready = null; return null }
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                if (utteranceId == null || utteranceId == currentUtteranceId) utterance?.complete(true)
            }
            @Deprecated("Deprecated in Java") override fun onError(utteranceId: String?) {
                if (utteranceId == null || utteranceId == currentUtteranceId) utterance?.complete(false)
            }
            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                if (utteranceId == null || utteranceId == currentUtteranceId) {
                    this@AndroidDeviceSpeaker.interrupted = true
                    utterance?.complete(false)
                }
            }
        })
        engine = tts
        val ok = withTimeoutOrNull(5_000) { deferred.await() } ?: false
        if (!ok) { shutdown(); return null }
        return engine
    }

    override suspend fun canSpeak(languageTag: String): Boolean {
        val e = engine() ?: return false
        val r = e.isLanguageAvailable(Locale.forLanguageTag(languageTag))
        return r >= TextToSpeech.LANG_AVAILABLE
    }

    override suspend fun speak(text: String, languageTag: String): Boolean {
        val e = engine() ?: return false
        if (e.setLanguage(Locale.forLanguageTag(languageTag)) < TextToSpeech.LANG_AVAILABLE) return false
        interrupted = false
        val done = CompletableDeferred<Boolean>()
        val id = UUID.randomUUID().toString()
        currentUtteranceId = id
        utterance = done
        if (e.speak(text.take(TextToSpeech.getMaxSpeechInputLength()), TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) {
            if (currentUtteranceId == id) { utterance = null; currentUtteranceId = null }
            return false
        }
        return try {
            withTimeoutOrNull(120_000) { done.await() } ?: false
        } finally {
            if (currentUtteranceId == id) {
                utterance = null
                currentUtteranceId = null
            }
            if (!done.isCompleted) {
                e.stop()
            }
        }
    }

    override fun stop() {
        interrupted = true
        utterance?.complete(false)
        engine?.stop()
    }

    override fun shutdown() {
        interrupted = true
        utterance?.complete(false)
        utterance = null
        currentUtteranceId = null
        engine?.let { it.stop(); it.shutdown() }
        engine = null; ready = null
    }
}
