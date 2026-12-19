package com.daraza.app.ai.sarvam

import com.daraza.app.ai.http.RetryPolicy
import com.daraza.app.ai.http.await
import com.daraza.app.ai.provider.AiError
import com.daraza.app.ai.provider.AiLanguages
import com.daraza.app.ai.provider.AiResult
import com.daraza.app.ai.provider.ApiKeySource
import com.daraza.app.ai.provider.ConnectionResult
import com.daraza.app.ai.provider.SpeechToTextProvider
import com.daraza.app.ai.provider.TranscriptionResult
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody

/**
 * Sarvam Saaras v4 speech-to-text (POST /speech-to-text, multipart). Speech recognition ONLY: no chat, no reasoning.
 * REST accepts at most 30 seconds, so longer audio is rejected locally before anything is uploaded.
 */
class SarvamSpeechToTextProvider(
    private val client: OkHttpClient,
    private val keySource: ApiKeySource,
    private val baseUrl: String = SarvamErrors.DEFAULT_BASE_URL,
    private val retry: RetryPolicy = RetryPolicy(),
    /** Sarvam has no key-check endpoint; the shared connection test (a tiny TTS call) is injected by the app. */
    private val connectionTest: suspend () -> ConnectionResult = { ConnectionResult.Failed(AiError.UnsupportedRequest("no connection test configured")) },
    private val model: String = MODEL,
) : SpeechToTextProvider {

    override suspend fun testConnection(): ConnectionResult = connectionTest()

    override suspend fun transcribe(audio: File, language: String?, mode: String?): AiResult<TranscriptionResult> {
        val lang = language?.takeIf { it.isNotBlank() } ?: AiLanguages.AUTO_DETECT
        if (lang != AiLanguages.AUTO_DETECT && AiLanguages.byCode(lang)?.sarvamStt != true) return AiResult.Failure(AiError.UnsupportedLanguage)
        validate(audio)?.let { return AiResult.Failure(it) }
        val key = when (val k = keySource.apiKey()) { is AiResult.Success -> k.value; is AiResult.Failure -> return k }
        return retry.run { _ ->
            val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("file", audio.name, audio.asRequestBody(mimeFor(audio)))
                .addFormDataPart("model", model)
                .addFormDataPart("mode", if (mode in MODES) mode!! else "transcribe")
                .addFormDataPart("language_code", lang)
                .build()
            val request = Request.Builder().url("${baseUrl.trimEnd('/')}/speech-to-text").header("api-subscription-key", key).post(body).build()
            when (val reply = client.await(request)) {
                is AiResult.Failure -> reply
                is AiResult.Success -> if (reply.value.code in 200..299) parse(reply.value.body)
                else AiResult.Failure(SarvamErrors.classify(reply.value.code, reply.value.body, reply.value.header("retry-after"), key))
            }
        }
    }

    private fun validate(file: File): AiError? {
        if (!file.isFile || file.length() == 0L) return AiError.EmptyAudio
        val ext = file.extension.lowercase()
        if (ext !in SUPPORTED) return AiError.UnsupportedAudio
        if (ext == "wav") {
            val info = WavInfo.read(file) ?: return AiError.UnsupportedAudio
            if (info.durationMillis < MIN_MILLIS) return AiError.EmptyAudio
            if (info.durationMillis > MAX_MILLIS) return AiError.AudioTooLong
        }
        if (file.length() > MAX_BYTES) return AiError.AudioTooLong
        return null
    }

    private fun parse(body: String): AiResult<TranscriptionResult> {
        val o = try { Json.parseToJsonElement(body) as? JsonObject } catch (_: Exception) { null } ?: return AiResult.Failure(AiError.InvalidResponse)
        val transcript = (o["transcript"] as? JsonPrimitive)?.contentOrNull ?: return AiResult.Failure(AiError.InvalidResponse)
        if (transcript.isBlank()) return AiResult.Failure(AiError.EmptyAudio)
        return AiResult.Success(TranscriptionResult(transcript.trim(), (o["language_code"] as? JsonPrimitive)?.contentOrNull, (o["language_probability"] as? JsonPrimitive)?.doubleOrNull))
    }

    private fun mimeFor(f: File) = when (f.extension.lowercase()) {
        "wav" -> "audio/wav"; "mp3" -> "audio/mpeg"; "aac" -> "audio/aac"; "m4a", "mp4" -> "audio/mp4"; "ogg", "opus" -> "audio/ogg"
        "flac" -> "audio/flac"; "webm" -> "audio/webm"; "amr" -> "audio/amr"; else -> "application/octet-stream"
    }.toMediaType()

    companion object {
        const val MODEL = "saaras:v4"
        const val MAX_MILLIS = 30_000L
        const val MIN_MILLIS = 400L
        const val MAX_BYTES = 12L * 1024 * 1024
        /** Saaras v4 modes this app uses: plain transcription, and `codemix` for Hindi-English speech. */
        val MODES = setOf("transcribe", "codemix")
        val SUPPORTED = setOf("wav", "mp3", "aac", "m4a", "mp4", "ogg", "opus", "flac", "webm", "amr")
    }
}
