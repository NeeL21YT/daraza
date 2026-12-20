package com.daraza.app.ai.local

import android.util.Log
import com.daraza.app.ai.intent.IntentSchema
import com.daraza.app.ai.provider.AiChatMessage
import com.daraza.app.ai.provider.AiError
import com.daraza.app.ai.provider.AiResult
import com.daraza.app.ai.provider.ChatOptions
import com.daraza.app.ai.provider.ChatResponse
import com.daraza.app.ai.provider.ChatRole
import com.daraza.app.ai.provider.ConversationProvider
import java.time.LocalDate

/** Adapts local text generation to the assistant's provider contract. */
class LocalConversationProvider(private val engine: LocalInferenceEngine) : ConversationProvider {
    override suspend fun testConnection() = com.daraza.app.ai.provider.ConnectionResult.Failed(AiError.UnsupportedRequest("Local AI does not use a network connection"))

    override suspend fun sendMessage(messages: List<AiChatMessage>, options: ChatOptions): AiResult<ChatResponse> {
        val readyState = engine.state.value as? LocalInferenceState.Ready ?: return AiResult.Failure(AiError.NotConfigured)
        val rawSystem = options.systemInstruction.orEmpty()
        val baseSystem = if (options.jsonSchema != null && rawSystem.length > MAX_FULL_SYSTEM_CHARS) {
            val today = TODAY_REGEX.find(rawSystem)?.groupValues?.getOrNull(1)
                ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                ?: LocalDate.now()
            val lang = LANG_REGEX.find(rawSystem)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() } ?: "English"
            IntentSchema.compactLocalPrompt(today, lang)
        } else {
            rawSystem
        }
        val system = if (readyState.model == LocalModelProfile.QWEN_600M || readyState.model == LocalModelProfile.QWEN_1_7B) {
            if (baseSystem.isBlank()) "/no_think" else "$baseSystem\n/no_think"
        } else {
            baseSystem
        }
        val recent = messages.takeLast(MAX_LOCAL_TURNS)
        val conversation = if (recent.size == 1 && recent[0].role == ChatRole.USER) {
            recent[0].text
        } else {
            val prior = recent.dropLast(1).joinToString("\n") { message ->
                val role = if (message.role == ChatRole.USER) "User" else "Assistant"
                "$role: ${message.text}"
            }
            val latest = recent.last()
            "Previous turns:\n$prior\n\nLatest User message (keep prior borrower/topic if this is a short follow-up):\n${latest.text}"
        }.takeLast(MAX_LOCAL_USER_CHARS)
        val cappedTokens = options.maxOutputTokens.coerceAtMost(if (options.jsonSchema != null) MAX_JSON_TOKENS else MAX_REPLY_TOKENS)
        val result = engine.generate(system, conversation, cappedTokens)
        return result.fold(
            onSuccess = { text ->
                val cleaned = THINK_BLOCK_REGEX.replace(text, "").trim()
                if (cleaned.isEmpty()) {
                    Log.w("LocalConversationProvider", "Empty output from ${readyState.model.id}")
                    AiResult.Failure(AiError.InvalidResponse)
                } else {
                    Log.w("LocalConversationProvider", "${readyState.model.id} output (${cleaned.length} chars): ${cleaned.take(240)}")
                    AiResult.Success(ChatResponse(cleaned))
                }
            },
            onFailure = { err ->
                val msg = err.message.orEmpty()
                val mapped = when {
                    msg.contains("cancel", ignoreCase = true) -> AiError.Cancelled
                    msg.contains("no local model", ignoreCase = true) -> AiError.NotConfigured
                    else -> AiError.InvalidResponse
                }
                AiResult.Failure(mapped)
            },
        )
    }

    private companion object {
        const val MAX_FULL_SYSTEM_CHARS = 1500
        const val MAX_LOCAL_TURNS = 4
        const val MAX_LOCAL_USER_CHARS = 2800
        const val MAX_JSON_TOKENS = 220
        const val MAX_REPLY_TOKENS = 192
        val TODAY_REGEX = Regex("""Today's date is (\d{4}-\d{2}-\d{2})""")
        val LANG_REGEX = Regex("""in ([A-Za-z]+) \(or the user's language\)""")
        val THINK_BLOCK_REGEX = Regex("""(?is)<think>.*?</think>\s*""")
    }
}
