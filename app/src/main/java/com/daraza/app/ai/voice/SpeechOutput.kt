package com.daraza.app.ai.voice

import com.daraza.app.ai.provider.AiError
import com.daraza.app.ai.provider.AiLanguages
import com.daraza.app.ai.provider.AiResult
import com.daraza.app.ai.provider.AudioResult
import com.daraza.app.ai.provider.TextToSpeechProvider
import com.daraza.app.ai.sarvam.SpeechText
import java.util.concurrent.atomic.AtomicInteger

/** Plays audio bytes. Implemented over MediaPlayer; faked in tests. [play] returns when playback ends, fails or is stopped. */
interface AudioPlayer {
    suspend fun play(audio: AudioResult): Boolean
    fun stop()
}

/** The phone's own text-to-speech engine, used when Sarvam cannot speak a language or is unavailable. */
interface DeviceSpeaker {
    /** True only if an installed voice really supports this language. */
    suspend fun canSpeak(languageTag: String): Boolean
    suspend fun speak(text: String, languageTag: String): Boolean
    /** True if the last [speak] attempt was stopped/interrupted rather than failing to start. */
    val wasInterrupted: Boolean get() = false
    fun stop()
    fun shutdown()
}

enum class TextOnlyReason { NOT_ENABLED, NO_VOICE_FOR_LANGUAGE, PROVIDER_FAILED, NOTHING_TO_SAY }

sealed interface SpokenResult {
    data object SarvamVoice : SpokenResult
    data object DeviceVoice : SpokenResult
    data object Stopped : SpokenResult
    /** Nothing was spoken. The text on screen is the answer. Never reported as success. */
    data class TextOnly(val reason: TextOnlyReason, val sarvamError: AiError? = null) : SpokenResult
}

/**
 * Chooses a voice honestly: Sarvam Bulbul when it is configured AND supports the language; otherwise the phone's own voice if one
 * is really installed for that language; otherwise nothing is spoken and the caller is told so. Failure to speak never blocks chat.
 */
class SpeechOutput(
    private val sarvam: TextToSpeechProvider,
    private val player: AudioPlayer,
    private val device: DeviceSpeaker,
    private val sarvamConfigured: suspend () -> Boolean,
    private val speakerFor: suspend () -> String?,
) {
    private val stopGen = AtomicInteger(0)

    suspend fun speak(text: String, languageCode: String): SpokenResult {
        val gen = stopGen.get()
        val spoken = SpeechText.prepare(text)
        if (spoken.isEmpty()) return SpokenResult.TextOnly(TextOnlyReason.NOTHING_TO_SAY)
        val language = AiLanguages.byCode(languageCode) ?: AiLanguages.default
        var sarvamError: AiError? = null
        if (language.sarvamTts && sarvamConfigured()) {
            val r = sarvam.speak(spoken, language.code, speakerFor())
            if (stopGen.get() != gen) return SpokenResult.Stopped
            when (r) {
                is AiResult.Success -> {
                    if (player.play(r.value)) return SpokenResult.SarvamVoice
                    if (stopGen.get() != gen) return SpokenResult.Stopped
                    sarvamError = AiError.InvalidResponse
                }
                is AiResult.Failure -> sarvamError = r.error
            }
        }
        val canUseDevice = device.canSpeak(language.androidLocaleTag)
        if (stopGen.get() != gen) return SpokenResult.Stopped
        if (canUseDevice) {
            if (device.speak(spoken, language.androidLocaleTag)) return SpokenResult.DeviceVoice
            if (stopGen.get() != gen || device.wasInterrupted) return SpokenResult.Stopped
            return SpokenResult.TextOnly(TextOnlyReason.PROVIDER_FAILED, sarvamError)
        }
        val reason = if (sarvamError != null) TextOnlyReason.PROVIDER_FAILED else TextOnlyReason.NO_VOICE_FOR_LANGUAGE
        return SpokenResult.TextOnly(reason, sarvamError)
    }

    fun stop() { stopGen.incrementAndGet(); player.stop(); device.stop() }
    fun release() { stopGen.incrementAndGet(); player.stop(); device.shutdown() }
}
