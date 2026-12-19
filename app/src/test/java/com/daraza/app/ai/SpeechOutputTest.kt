package com.daraza.app.ai

import com.daraza.app.ai.provider.AiError
import com.daraza.app.ai.provider.AiResult
import com.daraza.app.ai.provider.AudioResult
import com.daraza.app.ai.provider.ConnectionResult
import com.daraza.app.ai.provider.TextToSpeechProvider
import com.daraza.app.ai.voice.AudioPlayer
import com.daraza.app.ai.voice.DeviceSpeaker
import com.daraza.app.ai.voice.SpeechOutput
import com.daraza.app.ai.voice.SpokenResult
import com.daraza.app.ai.voice.TextOnlyReason
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechOutputTest {
    private class FakeTts(var result: AiResult<AudioResult>) : TextToSpeechProvider {
        val calls = mutableListOf<Triple<String, String, String?>>()
        override suspend fun testConnection() = ConnectionResult.Connected
        override suspend fun speak(text: String, language: String, speaker: String?): AiResult<AudioResult> { calls += Triple(text, language, speaker); return result }
    }
    private class FakePlayer(var succeeds: Boolean = true) : AudioPlayer {
        var played = 0; var stopped = 0
        override suspend fun play(audio: AudioResult): Boolean { played++; return succeeds }
        override fun stop() { stopped++ }
    }
    private class FakeDevice(val languages: Set<String>) : DeviceSpeaker {
        val spoken = mutableListOf<Pair<String, String>>(); var stopped = 0; var shutdown = 0
        override suspend fun canSpeak(languageTag: String) = languageTag in languages
        override suspend fun speak(text: String, languageTag: String): Boolean { spoken += text to languageTag; return true }
        override fun stop() { stopped++ }
        override fun shutdown() { shutdown++ }
    }

    private val audio = AudioResult(ByteArray(50), "audio/wav", "en-IN")
    private fun out(tts: FakeTts, player: FakePlayer = FakePlayer(), device: FakeDevice = FakeDevice(emptySet()), configured: Boolean = true, speaker: String? = null) =
        SpeechOutput(tts, player, device, { configured }, { speaker })

    @Test fun `a supported language is spoken by Sarvam`() = runTest {
        val tts = FakeTts(AiResult.Success(audio)); val player = FakePlayer()
        assertEquals(SpokenResult.SarvamVoice, out(tts, player, speaker = "ritu_hi_customer").speak("Rahul owes you ₹5,100.00.", "hi-IN"))
        assertEquals(1, player.played); assertEquals(Triple("Rahul owes you ₹5,100.00.", "hi-IN", "ritu_hi_customer"), tts.calls.single())
    }

    @Test fun `Assamese skips Sarvam entirely and uses an installed device voice`() = runTest {
        val tts = FakeTts(AiResult.Success(audio)); val device = FakeDevice(setOf("as-IN"))
        assertEquals(SpokenResult.DeviceVoice, out(tts, device = device).speak("নমস্কাৰ", "as-IN"))
        assertTrue(tts.calls.isEmpty()); assertEquals(1, device.spoken.size)
    }

    @Test fun `Assamese without a device voice is text only and says so`() = runTest {
        val r = out(FakeTts(AiResult.Success(audio))).speak("নমস্কাৰ", "as-IN")
        assertEquals(SpokenResult.TextOnly(TextOnlyReason.NO_VOICE_FOR_LANGUAGE), r)
    }

    @Test fun `if Sarvam fails the device voice is used, otherwise text only with the reason`() = runTest {
        val failing = FakeTts(AiResult.Failure(AiError.Network))
        assertEquals(SpokenResult.DeviceVoice, out(failing, device = FakeDevice(setOf("en-IN"))).speak("Hello", "en-IN"))
        assertEquals(SpokenResult.TextOnly(TextOnlyReason.PROVIDER_FAILED, AiError.Network), out(failing).speak("Hello", "en-IN"))
    }

    @Test fun `an unconfigured Sarvam is not called`() = runTest {
        val tts = FakeTts(AiResult.Success(audio))
        assertEquals(SpokenResult.TextOnly(TextOnlyReason.NO_VOICE_FOR_LANGUAGE), out(tts, configured = false).speak("Hello", "en-IN"))
        assertTrue(tts.calls.isEmpty())
    }

    @Test fun `playback failure is never reported as success`() = runTest {
        val r = out(FakeTts(AiResult.Success(audio)), FakePlayer(succeeds = false)).speak("Hello", "en-IN")
        assertTrue(r is SpokenResult.TextOnly)
    }

    @Test fun `markdown is stripped and empty text is not spoken`() = runTest {
        val tts = FakeTts(AiResult.Success(audio))
        out(tts).speak("**Bold** answer", "en-IN")
        assertEquals("Bold answer", tts.calls.single().first)
        assertEquals(SpokenResult.TextOnly(TextOnlyReason.NOTHING_TO_SAY), out(tts).speak("  ** ", "en-IN"))
    }

    @Test fun `stop and release stop both outputs`() {
        val p = FakePlayer(); val d = FakeDevice(emptySet()); val o = out(FakeTts(AiResult.Success(audio)), p, d)
        o.stop(); o.release()
        assertEquals(2, p.stopped); assertEquals(1, d.stopped); assertEquals(1, d.shutdown)
    }

    @Test fun `interrupted device speech returns Stopped instead of no voice`() = runTest {
        val d = object : DeviceSpeaker {
            override val wasInterrupted: Boolean = true
            override suspend fun canSpeak(languageTag: String) = true
            override suspend fun speak(text: String, languageTag: String) = false
            override fun stop() {}
            override fun shutdown() {}
        }
        val r = SpeechOutput(FakeTts(AiResult.Success(audio)), FakePlayer(), d, { false }, { null }).speak("Hello", "en-IN")
        assertEquals(SpokenResult.Stopped, r)
    }

    @Test fun `stopping Sarvam playback does not fall back to device voice or error`() = runTest {
        val tts = FakeTts(AiResult.Success(audio))
        val device = FakeDevice(setOf("en-IN"))
        lateinit var outRef: SpeechOutput
        val player = object : AudioPlayer {
            override suspend fun play(audio: AudioResult): Boolean {
                outRef.stop()
                return false
            }
            override fun stop() {}
        }
        outRef = SpeechOutput(tts, player, device, { true }, { null })
        assertEquals(SpokenResult.Stopped, outRef.speak("Hello", "en-IN"))
        assertTrue(device.spoken.isEmpty())
    }
}
