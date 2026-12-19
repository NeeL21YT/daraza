package com.daraza.app.ai.sarvam

import android.util.Base64
import com.daraza.app.ai.http.RetryPolicy
import com.daraza.app.ai.http.await
import com.daraza.app.ai.provider.AiError
import com.daraza.app.ai.provider.AiLanguages
import com.daraza.app.ai.provider.AiResult
import com.daraza.app.ai.provider.ApiKeySource
import com.daraza.app.ai.provider.AudioResult
import com.daraza.app.ai.provider.ConnectionResult
import com.daraza.app.ai.provider.TextToSpeechProvider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Sarvam Bulbul v4 Flash text-to-speech (POST /text-to-speech, JSON). Speech generation ONLY.
 * Languages Bulbul does not support (for example Assamese) are refused here, locally, so the caller can fall back honestly.
 */
class SarvamTextToSpeechProvider(
    private val client: OkHttpClient,
    private val keySource: ApiKeySource,
    private val baseUrl: String = SarvamErrors.DEFAULT_BASE_URL,
    private val retry: RetryPolicy = RetryPolicy(maxAttempts = 2),
    private val decode: (String) -> ByteArray? = ::decodeBase64,
    private val model: String = MODEL,
) : TextToSpeechProvider {

    override suspend fun speak(text: String, language: String, speaker: String?): AiResult<AudioResult> {
        if (AiLanguages.byCode(language)?.sarvamTts != true) return AiResult.Failure(AiError.UnsupportedLanguage)
        val clean = text.trim()
        if (clean.isEmpty()) return AiResult.Failure(AiError.UnsupportedRequest("nothing to say"))
        if (clean.length > MAX_CHARS) return AiResult.Failure(AiError.UnsupportedRequest("text too long for speech"))
        val key = when (val k = keySource.apiKey()) { is AiResult.Success -> k.value; is AiResult.Failure -> return k }
        return retry.run { _ -> call(key, clean, language, speaker) }
    }

    private suspend fun call(key: String, text: String, language: String, speaker: String?): AiResult<AudioResult> {
        val body = buildJsonObject {
            put("text", text)
            put("language_code", language)
            put("model", model)
            speaker?.trim()?.takeIf { it.isNotEmpty() }?.let { put("speaker", it) }
            put("output_audio_codec", "wav")
            put("speech_sample_rate", 22050)
        }
        val request = Request.Builder().url("${baseUrl.trimEnd('/')}/text-to-speech").header("api-subscription-key", key)
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        return when (val reply = client.await(request)) {
            is AiResult.Failure -> reply
            is AiResult.Success -> if (reply.value.code in 200..299) parse(reply.value.body, language)
            else AiResult.Failure(SarvamErrors.classify(reply.value.code, reply.value.body, reply.value.header("retry-after"), key))
        }
    }

    private fun parse(body: String, language: String): AiResult<AudioResult> {
        val o = try { Json.parseToJsonElement(body) as? JsonObject } catch (_: Exception) { null } ?: return AiResult.Failure(AiError.InvalidResponse)
        val first = ((o["audios"] as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return AiResult.Failure(AiError.InvalidResponse)
        val bytes = try { decode(first) } catch (_: IllegalArgumentException) { null } ?: return AiResult.Failure(AiError.InvalidResponse)
        // A real WAV starts with RIFF....WAVE; anything else is not audio we can play.
        if (bytes.size < 44 || String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF") return AiResult.Failure(AiError.InvalidResponse)
        return AiResult.Success(AudioResult(bytes, "audio/wav", language))
    }

    /** A real (tiny) synthesis proves the key. Sarvam documents no key-check endpoint; this costs a couple of characters of credit. */
    override suspend fun testConnection(): ConnectionResult {
        val key = when (val k = keySource.apiKey()) { is AiResult.Success -> k.value; is AiResult.Failure -> return ConnectionResult.Failed(k.error) }
        return when (val r = call(key, "Hello", "en-IN", null)) {
            is AiResult.Success -> ConnectionResult.Connected
            is AiResult.Failure -> ConnectionResult.Failed(r.error)
        }
    }

    companion object {
        const val MODEL = "bulbul:v4-flash"
        const val MAX_CHARS = 2500
        fun decodeBase64(s: String): ByteArray? = try { Base64.decode(s, Base64.DEFAULT) } catch (_: IllegalArgumentException) { null }
    }
}

/** Prepares an answer for speaking: no markdown or emoji, and short, because long audio is slow, costly and tiring. */
object SpeechText {
    const val DEFAULT_MAX = 500

    fun prepare(text: String, maxChars: Int = DEFAULT_MAX): String {
        val cleaned = text.replace(Regex("[*_`#>]+"), "").replace(Regex("\\p{So}|\\p{Cs}"), "").replace(Regex("\\s+"), " ").trim()
        if (cleaned.length <= maxChars) return cleaned
        val cut = cleaned.take(maxChars)
        val end = maxOf(cut.lastIndexOf('.'), cut.lastIndexOf('?'), cut.lastIndexOf('!'), cut.lastIndexOf('।'))
        return if (end > maxChars / 3) cut.substring(0, end + 1) else cut.substringBeforeLast(' ', cut).trimEnd(',', ';', ':') + "."
    }
}
