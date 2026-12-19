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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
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
    private val fallbackModels: suspend () -> List<String> = { emptyList() },
    private val nowMs: () -> Long = System::currentTimeMillis,
) : ConversationProvider {

    private val cooldownUntilMs = ConcurrentHashMap<String, Long>()
    @Volatile private var lastPrimaryModel: String? = null

    private val fastFallbackClient: OkHttpClient by lazy {
        val readTooLong = client.readTimeoutMillis > FALLBACK_READ_TIMEOUT_MS
        val callTooLong = client.callTimeoutMillis > FALLBACK_CALL_TIMEOUT_MS
        if (!readTooLong && !callTooLong) client
        else client.newBuilder().apply {
            if (readTooLong) readTimeout(FALLBACK_READ_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            if (callTooLong) callTimeout(FALLBACK_CALL_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        }.build()
    }

    override suspend fun sendMessage(messages: List<AiChatMessage>, options: ChatOptions): AiResult<ChatResponse> {
        if (messages.none { it.role == ChatRole.USER && it.text.isNotBlank() }) return AiResult.Failure(AiError.UnsupportedRequest("empty message"))
        val key = when (val k = keySource.apiKey()) {
            is AiResult.Success -> k.value
            is AiResult.Failure -> return k
        }
        val candidates = orderedCandidates()
        if (candidates.isEmpty()) return AiResult.Failure(AiError.ModelUnavailable)
        if (candidates.size == 1) return sendSingle(client, key, candidates[0], messages, options, useRetry = true)

        var bestFailure: AiError? = null
        candidates.forEachIndexed { index, modelId ->
            val http = if (index < candidates.lastIndex) fastFallbackClient else client
            when (val r = sendSingle(http, key, modelId, messages, options, useRetry = false)) {
                is AiResult.Success -> {
                    cooldownUntilMs.remove(modelId)
                    return r
                }
                is AiResult.Failure -> {
                    if (!shouldTryFallback(r.error)) return r
                    markCooldown(modelId, r.error)
                    bestFailure = pickMoreUsefulError(bestFailure, r.error)
                }
            }
        }
        return AiResult.Failure(bestFailure ?: AiError.ModelUnavailable)
    }

    private suspend fun sendSingle(
        http: OkHttpClient,
        key: String,
        modelId: String,
        messages: List<AiChatMessage>,
        options: ChatOptions,
        useRetry: Boolean,
    ): AiResult<ChatResponse> {
        // First try the full request (schema + low thinking). If Google rejects an optional field, retry once in plain JSON mode.
        val full = generate(http, key, modelId, messages, options, minimal = false, useRetry = useRetry)
        if (full is AiResult.Failure && full.error is AiError.UnsupportedRequest && (options.jsonSchema != null || supportsThinkingLevel(modelId))) {
            return generate(http, key, modelId, messages, options, minimal = true, useRetry = useRetry)
        }
        return full
    }

    private suspend fun generate(
        http: OkHttpClient,
        key: String,
        modelId: String,
        messages: List<AiChatMessage>,
        options: ChatOptions,
        minimal: Boolean,
        useRetry: Boolean,
    ): AiResult<ChatResponse> {
        val call: suspend () -> AiResult<ChatResponse> = {
            val request = Request.Builder()
                .url(endpoint(modelId, ":generateContent"))
                .header("x-goog-api-key", key)
                .post(GeminiWire.requestBody(messages, options, modelId, minimal).toString().toRequestBody(JSON_MEDIA))
                .build()
            when (val reply = http.await(request)) {
                is AiResult.Failure -> reply
                is AiResult.Success -> {
                    val r = reply.value
                    if (r.code in 200..299) GeminiWire.parseResponse(r.body, expectJson = options.json)
                    else AiResult.Failure(GeminiWire.classifyError(r.code, r.body, r.header("retry-after"), key))
                }
            }
        }
        return if (useRetry) retry.run { _ -> call() } else call()
    }

    /**
     * A real, minimal generateContent call. It proves the key, the selected model and generate access together; listing models
     * alone would only prove that the key exists. Only a 200 reports [ConnectionResult.Connected]. When fallback models are
     * configured, moves on through the chain if the selected model does not respond.
     */
    override suspend fun testConnection(): ConnectionResult {
        val key = when (val k = keySource.apiKey()) {
            is AiResult.Success -> k.value
            is AiResult.Failure -> return ConnectionResult.Failed(k.error)
        }
        val candidates = orderedCandidates(resetPrimaryCooldown = true)
        if (candidates.isEmpty()) return ConnectionResult.Failed(AiError.ModelUnavailable)
        val body = buildJsonObject {
            putJsonArray("contents") { add(buildJsonObject { put("role", "user"); putJsonArray("parts") { add(buildJsonObject { put("text", "Reply with the single word OK.") }) } }) }
            putJsonObject("generationConfig") { put("maxOutputTokens", 64) }
        }.toString()
        // A connection test makes one attempt per model: the user is waiting for an answer, and retries would blur "failed" vs "slow".
        var bestFailure: AiError? = null
        candidates.forEachIndexed { index, modelId ->
            val http = if (index < candidates.lastIndex) fastFallbackClient else client
            val request = Request.Builder().url(endpoint(modelId, ":generateContent")).header("x-goog-api-key", key)
                .post(body.toRequestBody(JSON_MEDIA)).build()
            when (val reply = http.await(request)) {
                is AiResult.Failure -> {
                    if (!shouldTryFallback(reply.error)) return ConnectionResult.Failed(reply.error)
                    markCooldown(modelId, reply.error)
                    bestFailure = pickMoreUsefulError(bestFailure, reply.error)
                }
                is AiResult.Success -> {
                    val r = reply.value
                    if (r.code in 200..299) {
                        cooldownUntilMs.remove(modelId)
                        return ConnectionResult.Connected
                    }
                    val err = GeminiWire.classifyError(r.code, r.body, r.header("retry-after"), key)
                    if (!shouldTryFallback(err)) return ConnectionResult.Failed(err)
                    markCooldown(modelId, err)
                    bestFailure = pickMoreUsefulError(bestFailure, err)
                }
            }
        }
        return ConnectionResult.Failed(bestFailure ?: AiError.ModelUnavailable)
    }

    private suspend fun orderedCandidates(resetPrimaryCooldown: Boolean = false): List<String> {
        val primary = model().trim()
        if (primary != lastPrimaryModel) {
            lastPrimaryModel = primary
            cooldownUntilMs.remove(primary)
        } else if (resetPrimaryCooldown) {
            cooldownUntilMs.remove(primary)
        }
        val raw = buildList {
            if (primary.isNotEmpty()) add(primary)
            for (f in fallbackModels()) {
                val clean = f.trim()
                if (clean.isNotEmpty() && clean !in this) add(clean)
            }
        }
        if (raw.size <= 1) return raw
        val now = nowMs()
        val ready = raw.filter { (cooldownUntilMs[it] ?: 0L) <= now }
        val cooling = raw.filter { (cooldownUntilMs[it] ?: 0L) > now }
        return ready + cooling
    }

    private fun shouldTryFallback(error: AiError): Boolean = when (error) {
        AiError.Timeout,
        AiError.ModelUnavailable,
        AiError.QuotaExceeded,
        AiError.InvalidResponse,
        is AiError.RateLimited,
        is AiError.Server,
        is AiError.UnsupportedRequest -> true
        else -> false
    }

    private fun markCooldown(modelId: String, error: AiError) {
        val durationMs = when (error) {
            AiError.ModelUnavailable, AiError.QuotaExceeded, is AiError.UnsupportedRequest -> 10 * 60_000L
            is AiError.RateLimited -> ((error.retryAfterSeconds ?: 60L).coerceIn(5L, 300L)) * 1000L
            AiError.Timeout, is AiError.Server, AiError.InvalidResponse -> 2 * 60_000L
            else -> 0L
        }
        if (durationMs > 0L) cooldownUntilMs[modelId] = nowMs() + durationMs
    }

    private fun pickMoreUsefulError(previous: AiError?, current: AiError): AiError = when {
        previous == null -> current
        previous == AiError.ModelUnavailable && current != AiError.ModelUnavailable -> current
        else -> previous
    }

    private fun endpoint(modelId: String, suffix: String) = "${baseUrl.trimEnd('/')}/models/$modelId$suffix".toHttpUrl()

    companion object {
        const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com/v1beta"
        private const val FALLBACK_READ_TIMEOUT_MS = 15_000
        private const val FALLBACK_CALL_TIMEOUT_MS = 20_000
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
