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
        val conversation = formatConversationPrompt(recent).takeLast(MAX_LOCAL_USER_CHARS)
        val cappedTokens = options.maxOutputTokens.coerceAtMost(if (options.jsonSchema != null) MAX_JSON_TOKENS else MAX_REPLY_TOKENS)
        val result = engine.generate(system, conversation, cappedTokens)
        val initialText = result.getOrNull()?.let { THINK_BLOCK_REGEX.replace(it, "").trim() }
        if (initialText != null && initialText.isEmpty() && options.jsonSchema != null) {
            val nudge = "$conversation\n\nReturn ONLY a single valid JSON object starting with {."
            val retryResult = engine.generate(system, nudge.takeLast(MAX_LOCAL_USER_CHARS), cappedTokens)
            val retryText = retryResult.getOrNull()?.let { THINK_BLOCK_REGEX.replace(it, "").trim() }
            if (!retryText.isNullOrEmpty()) {
                Log.w("LocalConversationProvider", "${readyState.model.id} retry output (${retryText.length} chars): ${retryText.take(240)}")
                return AiResult.Success(ChatResponse(retryText))
            }
        }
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

    internal companion object {
        private const val MAX_FULL_SYSTEM_CHARS = 1500
        private const val MAX_LOCAL_TURNS = 4
        private const val MAX_LOCAL_PRIOR_MESSAGES = 2
        private const val MAX_LOCAL_USER_CHARS = 2800
        private const val MAX_JSON_TOKENS = 220
        private const val MAX_REPLY_TOKENS = 192
        private val TODAY_REGEX = Regex("""Today's date is (\d{4}-\d{2}-\d{2})""")
        private val LANG_REGEX = Regex("""in ([A-Za-z]+) \(or the user's language\)""")
        private val THINK_BLOCK_REGEX = Regex("""(?is)<think>.*?</think>\s*""")
        private val EXPLICIT_NAMED_TRANSACTION = Regex(
            """(?<!\p{L})[A-Za-z\u0900-\u097F]{2,}\s+(?:ko|को|ne|ने|paid|returned|repaid)(?!\p{L})|\b(?:lent|lend|gave)\s+[A-Za-z\u0900-\u097F]{2,}\b""",
            RegexOption.IGNORE_CASE,
        )
        private val EXPLICIT_NAMED_QUERY = Regex(
            """\b(?:from|of)\s+[A-Za-z\u0900-\u097F]{2,}|[A-Za-z\u0900-\u097F]{2,}'s\b""",
            RegexOption.IGNORE_CASE,
        )
        private val STANDALONE_PORTFOLIO_OR_CONCEPT = Regex(
            """\b(?:who\s+owes|overdue|how\s+many|total\s+lent|all\s+loans|everyone|what\s+is\s+(?:simple|compound))\b""",
            RegexOption.IGNORE_CASE,
        )
        private val FOLLOW_UP_PREFIX = Regex(
            """^(?:what about|how about|and |aur |और |or |then |what if\b|if |suppose\b|agar\b|अगर|क्या अगर)""",
            RegexOption.IGNORE_CASE,
        )
        private val PRONOUN_CUE = Regex(
            """\b(he|him|his|she|her|hers|they|them|their|it|uska|uski|uske|unse|unka|unki|unke|this loan|that loan|the loan)\b|वह|उसका|उसकी|उसके|उनका|उनसे""",
            RegexOption.IGNORE_CASE,
        )

        /**
         * Small local GGUF models bleed prior borrowers/amounts from earlier unrelated turns when given full chat history.
         * Send prior turns ONLY when the latest message is actually a short follow-up, clarification answer, or pronoun reference.
         */
        internal fun formatConversationPrompt(recent: List<AiChatMessage>): String {
            val latest = recent.lastOrNull() ?: return ""
            if (recent.size <= 1 || !needsPriorContext(latest.text)) return latest.text
            val prior = recent.dropLast(1).takeLast(MAX_LOCAL_PRIOR_MESSAGES).joinToString("\n") { message ->
                val role = if (message.role == ChatRole.USER) "User" else "Assistant"
                "$role: ${message.text}"
            }
            return "Recent turns:\n$prior\n\nLatest User message (keep prior topic/date for follow-ups; if it says 'all', 'all borrowers', 'all lenders', or 'everyone', set borrower_name:null; questions stay GET_* queries, never RECORD_REPAYMENT/CREATE_LOAN):\n${latest.text}"
        }

        internal fun needsPriorContext(latestText: String): Boolean {
            val trimmed = latestText.trim()
            if (trimmed.isEmpty()) return false
            if (STANDALONE_PORTFOLIO_OR_CONCEPT.containsMatchIn(trimmed)) return false
            if (FOLLOW_UP_PREFIX.containsMatchIn(trimmed)) return true
            if (EXPLICIT_NAMED_TRANSACTION.containsMatchIn(trimmed) || EXPLICIT_NAMED_QUERY.containsMatchIn(trimmed)) return false
            val words = trimmed.split(Regex("\\s+"))
            if (words.size <= 6) return true
            return PRONOUN_CUE.containsMatchIn(trimmed)
        }
    }
}
