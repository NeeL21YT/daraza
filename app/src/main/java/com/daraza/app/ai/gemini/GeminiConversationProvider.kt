package com.daraza.app.ai.gemini

import com.daraza.app.ai.http.RetryPolicy
import com.daraza.app.ai.http.await
import com.daraza.app.ai.provider.AiChatMessage
import com.daraza.app.ai.provider.AiError
import com.daraza.app.ai.provider.AiResult
import com.daraza.app.ai.provider.ApiKeySource
import com.daraza.app.ai.provider.ChatOptions
import com.daraza.app.ai.provider.ChatResponse
import com.daraza.app.ai.provider.ChatRole
import com.daraza.app.ai.provider.ConnectionResult
import com.daraza.app.ai.provider.ConversationProvider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Google Gemini Developer API (generateContent), called directly from the phone with the user's own key.
 * The key travels only in the `x-goog-api-key` header (never in a URL, so it cannot end up in a URL log).
 * The model id is read from settings on every call. Every response is validated before anyone uses it.
 */
class GeminiConversationProvider(
    private val client: OkHttpClient,
    private val keySource: ApiKeySource,
    private val model: suspend () -> String,
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val retry: RetryPolicy = RetryPolicy(),
) : ConversationProvider {

    override suspend fun sendMessage(messages: List<AiChatMessage>, options: ChatOptions): AiResult<ChatResponse> {
        if (messages.none { it.role == ChatRole.USER && it.text.isNotBlank() }) return AiResult.Failure(AiError.UnsupportedRequest("empty message"))
        val key = when (val k = keySource.apiKey()) {
            is AiResult.Success -> k.value
            is AiResult.Failure -> return k
        }
        val modelId = model()
        // First try the full request (schema + low thinking). If Google rejects an optional field, retry once in plain JSON mode.
        val full = generate(key, modelId, messages, options, minimal = false)
        if (full is AiResult.Failure && full.error is AiError.UnsupportedRequest && (options.jsonSchema != null || supportsThinkingLevel(modelId))) {
            return generate(key, modelId, messages, options, minimal = true)
        }
        return full
    }

    private suspend fun generate(key: String, modelId: String, messages: List<AiChatMessage>, options: ChatOptions, minimal: Boolean): AiResult<ChatResponse> =
        retry.run { _ ->
            val request = Request.Builder()
                .url(endpoint(modelId, ":generateContent"))
                .header("x-goog-api-key", key)
                .post(GeminiWire.requestBody(messages, options, modelId, minimal).toString().toRequestBody(JSON_MEDIA))
                .build()
            when (val reply = client.await(request)) {
                is AiResult.Failure -> reply
                is AiResult.Success -> {
                    val r = reply.value
                    if (r.code in 200..299) GeminiWire.parseResponse(r.body, expectJson = options.json)
                    else AiResult.Failure(GeminiWire.classifyError(r.code, r.body, r.header("retry-after"), key))
                }
            }
        }

    /**
     * A real, minimal generateContent call. It proves the key, the selected model and generate access together; listing models
     * alone would only prove that the key exists. Only a 200 reports [ConnectionResult.Connected].
     */
    override suspend fun testConnection(): ConnectionResult {
        val key = when (val k = keySource.apiKey()) {
            is AiResult.Success -> k.value
            is AiResult.Failure -> return ConnectionResult.Failed(k.error)
        }
        val modelId = model()
        val body = buildJsonObject {
            putJsonArray("contents") { add(buildJsonObject { put("role", "user"); putJsonArray("parts") { add(buildJsonObject { put("text", "Reply with the single word OK.") }) } }) }
            putJsonObject("generationConfig") { put("maxOutputTokens", 64) }
        }
        val request = Request.Builder().url(endpoint(modelId, ":generateContent")).header("x-goog-api-key", key)
            .post(body.toString().toRequestBody(JSON_MEDIA)).build()
        // A connection test is a single attempt: the user is waiting for an answer, and retries would blur "failed" vs "slow".
        return when (val reply = client.await(request)) {
            is AiResult.Failure -> ConnectionResult.Failed(reply.error)
            is AiResult.Success -> if (reply.value.code in 200..299) ConnectionResult.Connected
            else ConnectionResult.Failed(GeminiWire.classifyError(reply.value.code, reply.value.body, reply.value.header("retry-after"), key))
        }
    }

    private fun endpoint(modelId: String, suffix: String) = "${baseUrl.trimEnd('/')}/models/$modelId$suffix".toHttpUrl()

    companion object {
        const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com/v1beta"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        fun supportsThinkingLevel(modelId: String) = modelId.startsWith("gemini-3")
    }
}

/** Pure request building and response validation, separated from I/O so it can be tested exhaustively. */
internal object GeminiWire {
    private val lenient = Json { ignoreUnknownKeys = true; isLenient = true }

    fun requestBody(messages: List<AiChatMessage>, options: ChatOptions, modelId: String, minimal: Boolean): JsonObject {
        // Gemini wants alternating roles: merge consecutive turns of the same role.
        val merged = ArrayList<AiChatMessage>()
        for (m in messages.filter { it.text.isNotBlank() }) {
            val last = merged.lastOrNull()
            if (last != null && last.role == m.role) merged[merged.lastIndex] = last.copy(text = last.text + "\n" + m.text) else merged += m
        }
        return buildJsonObject {
            options.systemInstruction?.takeIf { it.isNotBlank() }?.let { sys ->
                putJsonObject("systemInstruction") { putJsonArray("parts") { add(buildJsonObject { put("text", sys) }) } }
            }
            putJsonArray("contents") {
                for (m in merged) add(buildJsonObject {
                    put("role", if (m.role == ChatRole.USER) "user" else "model")
                    putJsonArray("parts") { add(buildJsonObject { put("text", m.text) }) }
                })
            }
            putJsonObject("generationConfig") {
                put("maxOutputTokens", options.maxOutputTokens)
                if (options.json) put("responseMimeType", "application/json")
                if (!minimal && options.jsonSchema != null) put("responseJsonSchema", options.jsonSchema)
                if (!minimal && GeminiConversationProvider.supportsThinkingLevel(modelId)) {
                    putJsonObject("thinkingConfig") { put("thinkingLevel", "LOW") }
                }
            }
        }
    }

    fun parseResponse(body: String, expectJson: Boolean): AiResult<ChatResponse> {
        val root = try { lenient.parseToJsonElement(body).jsonObject } catch (_: Exception) { return AiResult.Failure(AiError.InvalidResponse) }
        val candidates = (root["candidates"] as? JsonArray)
        if (candidates.isNullOrEmpty()) {
            val blocked = root["promptFeedback"]?.let { (it as? JsonObject)?.get("blockReason")?.jsonPrimitive?.contentOrNull }
            return AiResult.Failure(if (blocked != null) AiError.ContentBlocked else AiError.InvalidResponse)
        }
        val candidate = candidates[0] as? JsonObject ?: return AiResult.Failure(AiError.InvalidResponse)
        val finish = candidate["finishReason"]?.jsonPrimitive?.contentOrNull
        if (finish in BLOCKED_FINISH) return AiResult.Failure(AiError.ContentBlocked)
        val parts = ((candidate["content"] as? JsonObject)?.get("parts") as? JsonArray) ?: return AiResult.Failure(AiError.InvalidResponse)
        val text = parts.mapNotNull { p ->
            val o = p as? JsonObject ?: return@mapNotNull null
            if ((o["thought"] as? JsonPrimitive)?.contentOrNull == "true") null else (o["text"] as? JsonPrimitive)?.contentOrNull
        }.joinToString("")
        if (text.isBlank()) return AiResult.Failure(AiError.InvalidResponse)
        // A structured answer cut off by the token limit is not usable: never parse half a JSON document.
        if (expectJson && finish == "MAX_TOKENS") return AiResult.Failure(AiError.InvalidResponse)
        return AiResult.Success(ChatResponse(text.trim()))
    }

    fun classifyError(code: Int, body: String, retryAfterHeader: String?, key: String): AiError {
        val err = try { lenient.parseToJsonElement(body).jsonObject["error"] as? JsonObject } catch (_: Exception) { null }
        val message = (err?.get("message") as? JsonPrimitive)?.contentOrNull.orEmpty()
        val status = (err?.get("status") as? JsonPrimitive)?.contentOrNull.orEmpty()
        val textCode = (err?.get("code") as? JsonPrimitive)?.contentOrNull.orEmpty()
        val haystack = "$message $status $textCode".lowercase()
        val detail = redact(message, key)
        return when {
            code == 401 || code == 403 -> AiError.InvalidApiKey
            "api key not valid" in haystack || "api_key_invalid" in haystack || "invalid api key" in haystack || "api key expired" in haystack -> AiError.InvalidApiKey
            code == 400 && "api key" in haystack && ("invalid" in haystack || "not valid" in haystack) -> AiError.InvalidApiKey
            code == 402 -> AiError.QuotaExceeded
            code == 404 || "model_not_found" in haystack || (code == 400 && "model" in haystack && ("not found" in haystack || "not supported" in haystack || "is not available" in haystack)) -> AiError.ModelUnavailable
            code == 429 -> if ("per day" in haystack || "daily" in haystack) AiError.QuotaExceeded else AiError.RateLimited(retryAfter(retryAfterHeader, err))
            code == 408 -> AiError.Timeout
            code in 500..599 -> AiError.Server(code)
            code == 400 || code == 422 -> AiError.UnsupportedRequest(detail.take(160))
            else -> AiError.UnsupportedRequest("HTTP $code")
        }
    }

    private fun retryAfter(header: String?, err: JsonObject?): Long? {
        header?.trim()?.toLongOrNull()?.let { return it }
        // Google reports "retryDelay": "33s" inside error.details.
        val details = err?.get("details") as? JsonArray ?: return null
        for (d in details) {
            val delay = ((d as? JsonObject)?.get("retryDelay") as? JsonPrimitive)?.contentOrNull ?: continue
            Regex("(\\d+)").find(delay)?.value?.toLongOrNull()?.let { return it }
        }
        return null
    }

    /** Provider messages are shown to the user; make sure nothing key-shaped can ride along. */
    fun redact(text: String, key: String): String =
        text.replace(key, "[key]").replace(Regex("AIza[0-9A-Za-z_\\-]{20,}"), "[key]")

    private val BLOCKED_FINISH = setOf("SAFETY", "PROHIBITED_CONTENT", "BLOCKLIST", "SPII", "RECITATION", "IMAGE_SAFETY")
}
