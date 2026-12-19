package com.daraza.app.ai

import com.daraza.app.ai.http.RetryPolicy
import com.daraza.app.ai.provider.AiError
import com.daraza.app.ai.provider.AiLanguages
import com.daraza.app.ai.provider.AiResult
import com.daraza.app.ai.provider.ApiKeySource
import com.daraza.app.ai.provider.ConnectionResult
import com.daraza.app.ai.sarvam.SarvamSpeechToTextProvider
import com.daraza.app.ai.sarvam.SarvamTextToSpeechProvider
import com.daraza.app.ai.sarvam.SpeechText
import com.daraza.app.ai.sarvam.WavInfo
import java.io.File
import java.util.Base64
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SarvamProviderTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var server: MockWebServer
    private val key = "sarvam-secret-key-0123456789"
    private val keySource = ApiKeySource { AiResult.Success(key) }
    private val fastRetry = RetryPolicy(maxAttempts = 3, sleep = {})

    @Before fun start() { server = MockWebServer().also { it.start() } }
    @After fun stop() { server.shutdown() }

    private fun stt(connection: ConnectionResult = ConnectionResult.Connected) =
        SarvamSpeechToTextProvider(OkHttpClient(), keySource, server.url("").toString(), fastRetry, { connection })

    private fun tts() = SarvamTextToSpeechProvider(OkHttpClient(), keySource, server.url("").toString(), fastRetry, { Base64.getDecoder().decode(it) })

    /** 16 kHz mono 16-bit silence, with a loud sample so it is not "empty". */
    private fun wav(millis: Long, name: String = "rec.wav"): File {
        val samples = (16_000 * millis / 1000).toInt()
        val f = tmp.newFile(name)
        f.writeBytes(WavInfo.header(samples * 2, 16_000) + ByteArray(samples * 2))
        return f
    }

    private fun sttOk(text: String = "Rahul ne do hazaar diye", lang: String? = "hi-IN") =
        MockResponse().setBody("""{"request_id":"r1","transcript":"$text","language_code":${if (lang == null) "null" else "\"$lang\""},"language_probability":0.93}""")

    private fun err(code: Int, errCode: String, msg: String) = MockResponse().setResponseCode(code).setBody("""{"error":{"message":"$msg","code":"$errCode","request_id":"x"}}""")

    // ------------------------------------------------------------------ speech to text

    @Test fun `transcription sends the documented multipart request`() = runTest {
        server.enqueue(sttOk())
        val r = stt().transcribe(wav(3_000), AiLanguages.AUTO_DETECT) as AiResult.Success
        assertEquals("Rahul ne do hazaar diye", r.value.text); assertEquals("hi-IN", r.value.languageCode); assertEquals(0.93, r.value.languageProbability!!, 0.001)
        val req = server.takeRequest()
        assertEquals("/speech-to-text", req.path); assertEquals(key, req.getHeader("api-subscription-key"))
        assertTrue(req.getHeader("Content-Type")!!.startsWith("multipart/form-data"))
        val body = req.body.readUtf8()
        for (needle in listOf("name=\"file\"", "name=\"model\"", "saaras:v4", "name=\"mode\"", "transcribe", "name=\"language_code\"", "unknown", "audio/wav")) assertTrue(needle, body.contains(needle))
        assertFalse(req.requestUrl.toString().contains(key))
    }

    @Test fun `a chosen language is sent and an unsupported one never reaches the network`() = runTest {
        server.enqueue(sttOk(lang = null))
        stt().transcribe(wav(2_000), "bn-IN")
        assertTrue(server.takeRequest().body.readUtf8().contains("bn-IN"))
        assertEquals(AiResult.Failure(AiError.UnsupportedLanguage), stt().transcribe(wav(2_000, "b.wav"), "xx-YY"))
        assertEquals(AiResult.Failure(AiError.UnsupportedLanguage), stt().transcribe(wav(2_000, "c.wav"), "fr-FR"))
        assertEquals(1, server.requestCount)
    }

    @Test fun `recordings longer than 30 seconds are refused before upload`() = runTest {
        assertEquals(AiResult.Failure(AiError.AudioTooLong), stt().transcribe(wav(30_500), null))
    }

    @Test fun `empty and silent-short recordings are refused`() = runTest {
        assertEquals(AiResult.Failure(AiError.EmptyAudio), stt().transcribe(tmp.newFile("zero.wav"), null))
        assertEquals(AiResult.Failure(AiError.EmptyAudio), stt().transcribe(wav(100, "tiny.wav"), null))
        assertEquals(AiResult.Failure(AiError.EmptyAudio), stt().transcribe(File(tmp.root, "missing.wav"), null))
        assertEquals(0, server.requestCount)
    }

    @Test fun `unsupported or corrupt audio files are refused locally`() = runTest {
        assertEquals(AiResult.Failure(AiError.UnsupportedAudio), stt().transcribe(tmp.newFile("a.txt").also { it.writeText("hello") }, null))
        assertEquals(AiResult.Failure(AiError.UnsupportedAudio), stt().transcribe(tmp.newFile("fake.wav").also { it.writeBytes(ByteArray(500) { 7 }) }, null))
        assertEquals(0, server.requestCount)
    }

    @Test fun `server-side audio errors are classified`() = runTest {
        server.enqueue(err(400, "invalid_request_error", "Audio duration exceeds the maximum limit of 30 seconds."))
        assertEquals(AiResult.Failure(AiError.AudioTooLong), stt().transcribe(wav(2_000), null))
        server.enqueue(err(400, "invalid_request_error", "Failed to read the file, please check the audio format"))
        assertEquals(AiResult.Failure(AiError.UnsupportedAudio), stt().transcribe(wav(2_000, "x.wav"), null))
        server.enqueue(err(400, "invalid_request_error", "Invalid language_code"))
        assertEquals(AiResult.Failure(AiError.UnsupportedLanguage), stt().transcribe(wav(2_000, "y.wav"), null))
        assertEquals(3, server.requestCount)
    }

    @Test fun `bad key quota and rate limits`() = runTest {
        server.enqueue(err(403, "invalid_api_key_error", "Invalid API key"))
        assertEquals(AiResult.Failure(AiError.InvalidApiKey), stt().transcribe(wav(2_000), null))
        server.enqueue(err(402, "insufficient_quota_error", "No credits available."))
        assertEquals(AiResult.Failure(AiError.QuotaExceeded), stt().transcribe(wav(2_000, "q.wav"), null))
        repeat(3) { server.enqueue(err(429, "rate_limit_exceeded_error", "slow down").addHeader("Retry-After", "4")) }
        assertEquals(AiResult.Failure(AiError.RateLimited(4)), stt().transcribe(wav(2_000, "r.wav"), null))
        assertEquals(5, server.requestCount) // 403 and 402 are never retried; 429 is, up to the limit
    }

    @Test fun `5xx recovers on retry`() = runTest {
        server.enqueue(err(503, "model_overloaded", "busy")); server.enqueue(sttOk())
        assertTrue(stt().transcribe(wav(2_000), null) is AiResult.Success)
    }

    @Test fun `blank transcript means nothing was heard and garbage means invalid response`() = runTest {
        server.enqueue(MockResponse().setBody("""{"request_id":"r","transcript":"  ","language_code":"en-IN"}"""))
        assertEquals(AiResult.Failure(AiError.EmptyAudio), stt().transcribe(wav(2_000), null))
        repeat(3) { server.enqueue(MockResponse().setBody("<html/>")) }
        assertEquals(AiResult.Failure(AiError.InvalidResponse), stt().transcribe(wav(2_000, "g.wav"), null))
    }

    @Test fun `WAV headers are read correctly`() {
        val info = WavInfo.read(wav(1_500))!!
        assertEquals(16_000, info.sampleRate); assertEquals(1, info.channels); assertEquals(16, info.bitsPerSample); assertEquals(1_500, info.durationMillis)
        assertEquals(null, WavInfo.read(tmp.newFile("junk.wav").also { it.writeText("not a wav file at all, not even close, no") }))
    }

    // ------------------------------------------------------------------ text to speech

    private fun fakeWavBase64(bytes: Int = 4_000): String = Base64.getEncoder().encodeToString(WavInfo.header(bytes, 22_050) + ByteArray(bytes))

    @Test fun `speech request uses the documented fields and decodes the base64 audio`() = runTest {
        server.enqueue(MockResponse().setBody("""{"request_id":"r","audios":["${fakeWavBase64()}"]}"""))
        val r = tts().speak("Rahul owes you five thousand rupees.", "hi-IN", "ritu_hi_customer") as AiResult.Success
        assertEquals("audio/wav", r.value.mimeType); assertEquals(4_044, r.value.bytes.size)
        assertEquals("RIFF", String(r.value.bytes, 0, 4))
        val req = server.takeRequest(); val body = Json.parseToJsonElement(req.body.readUtf8()).jsonObject
        assertEquals("/text-to-speech", req.path); assertEquals(key, req.getHeader("api-subscription-key"))
        assertEquals("bulbul:v4-flash", body["model"]!!.jsonPrimitive.content); assertEquals("hi-IN", body["language_code"]!!.jsonPrimitive.content)
        assertEquals("ritu_hi_customer", body["speaker"]!!.jsonPrimitive.content); assertEquals("Rahul owes you five thousand rupees.", body["text"]!!.jsonPrimitive.content)
    }

    @Test fun `without a chosen speaker the field is omitted so the model default applies`() = runTest {
        server.enqueue(MockResponse().setBody("""{"audios":["${fakeWavBase64()}"]}"""))
        tts().speak("Hello", "en-IN", "  ")
        assertFalse(Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject.containsKey("speaker"))
    }

    @Test fun `languages Bulbul does not speak are refused without a request`() = runTest {
        assertEquals(AiResult.Failure(AiError.UnsupportedLanguage), tts().speak("নমস্কাৰ", "as-IN"))
        assertEquals(AiResult.Failure(AiError.UnsupportedLanguage), tts().speak("hi", "xx-IN"))
        assertEquals(0, server.requestCount)
        assertTrue(AiLanguages.byCode("as-IN")!!.sarvamStt && !AiLanguages.byCode("as-IN")!!.sarvamTts)
    }

    @Test fun `empty and over-long text never reaches the network`() = runTest {
        assertTrue(tts().speak("   ", "en-IN") is AiResult.Failure)
        assertTrue(tts().speak("x".repeat(2_501), "en-IN") is AiResult.Failure)
        assertEquals(0, server.requestCount)
    }

    @Test fun `corrupt audio responses are invalid not played`() = runTest {
        // InvalidResponse is retried (3 attempts in this test policy), so each bad reply is queued three times.
        for (bad in listOf("""{"audios":["!!!not base64!!!"]}""", """{"audios":["${Base64.getEncoder().encodeToString(ByteArray(100))}"]}""", """{"audios":[]}""")) {
            repeat(3) { server.enqueue(MockResponse().setBody(bad)) }
            assertEquals(AiResult.Failure(AiError.InvalidResponse), tts().speak("hi", "en-IN"))
        }
    }

    @Test fun `TTS errors are classified and a 400 about the speaker is reported not hidden`() = runTest {
        server.enqueue(err(403, "invalid_api_key_error", "bad key"))
        assertEquals(AiResult.Failure(AiError.InvalidApiKey), tts().speak("hi", "en-IN"))
        server.enqueue(err(400, "invalid_request_error", "Speaker 'x' is not valid for model bulbul:v4-flash"))
        assertTrue((tts().speak("hi", "en-IN", "x") as AiResult.Failure).error is AiError.UnsupportedRequest)
    }

    @Test fun `connection test is a real synthesis and only a 200 connects`() = runTest {
        server.enqueue(MockResponse().setBody("""{"audios":["${fakeWavBase64()}"]}"""))
        assertEquals(ConnectionResult.Connected, tts().testConnection())
        server.enqueue(err(403, "invalid_api_key_error", "bad key"))
        assertEquals(ConnectionResult.Failed(AiError.InvalidApiKey), tts().testConnection())
        assertEquals(ConnectionResult.Connected, stt(ConnectionResult.Connected).testConnection())
    }

    // ------------------------------------------------------------------ text preparation

    @Test fun `speech text is cleaned and shortened at a sentence boundary`() {
        assertEquals("Rahul owes you ₹5,100.00.", SpeechText.prepare("**Rahul** owes you ₹5,100.00. 🎉"))
        val long = "First sentence here. " + "Another sentence that goes on and on. ".repeat(30)
        val spoken = SpeechText.prepare(long, 100)
        assertTrue(spoken.length <= 101); assertTrue(spoken.endsWith("."))
        assertNotNull(SpeechText.prepare("no punctuation " + "word ".repeat(200), 80))
    }

    @Test fun `base64 audio decodes byte for byte`() {
        val raw = WavInfo.header(8, 22_050) + ByteArray(8) { it.toByte() }
        assertArrayEquals(raw, Base64.getDecoder().decode(Base64.getEncoder().encodeToString(raw)))
    }
}
