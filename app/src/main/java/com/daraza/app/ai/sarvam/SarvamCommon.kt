package com.daraza.app.ai.sarvam

import com.daraza.app.ai.provider.AiError
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

internal object SarvamErrors {
    const val DEFAULT_BASE_URL = "https://api.sarvam.ai"
    private val lenient = Json { ignoreUnknownKeys = true; isLenient = true }

    /**
     * Sarvam reports auth failures as 403 (not 401), quota as 402, and validation as 400. Bodies are
     * `{"error":{"message","code","request_id"}}`, except deprecated-model errors which use `{"detail": "..."}`.
     */
    fun classify(code: Int, body: String, retryAfter: String?, key: String): AiError {
        val root = try { lenient.parseToJsonElement(body) as? JsonObject } catch (_: Exception) { null }
        val err = root?.get("error") as? JsonObject
        val message = ((err?.get("message") ?: root?.get("detail")) as? JsonPrimitive)?.contentOrNull.orEmpty().replace(key, "[key]")
        val errCode = (err?.get("code") as? JsonPrimitive)?.contentOrNull.orEmpty()
        val h = "$message $errCode".lowercase()
        return when {
            code == 403 || code == 401 || "invalid_api_key" in h -> AiError.InvalidApiKey
            code == 402 || "insufficient_quota" in h -> AiError.QuotaExceeded
            code == 429 -> AiError.RateLimited(retryAfter?.trim()?.toLongOrNull())
            code == 408 || code == 504 -> AiError.Timeout
            code in 500..599 -> AiError.Server(code)
            code == 400 || code == 422 -> when {
                "duration" in h && ("30" in h || "exceed" in h || "maximum" in h || "long" in h) -> AiError.AudioTooLong
                "file type" in h || "audio format" in h || "failed to read the file" in h || "unsupported audio" in h -> AiError.UnsupportedAudio
                "language" in h -> AiError.UnsupportedLanguage
                else -> AiError.UnsupportedRequest(message.take(160))
            }
            code == 404 -> AiError.UnsupportedRequest(message.take(160).ifEmpty { "not found" })
            else -> AiError.UnsupportedRequest("HTTP $code")
        }
    }
}
