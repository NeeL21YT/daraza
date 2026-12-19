package com.daraza.app.ai.provider

import kotlinx.serialization.json.JsonObject

enum class ChatRole { USER, MODEL }

/** A turn sent to the model. Contains only conversation text, never credentials. */
data class AiChatMessage(val role: ChatRole, val text: String)

/**
 * @property systemInstruction the assistant's standing rules.
 * @property jsonSchema when set, the model must answer with JSON matching this schema (structured output).
 */
data class ChatOptions(
    val systemInstruction: String? = null,
    val jsonSchema: JsonObject? = null,
    val json: Boolean = jsonSchema != null,
    val maxOutputTokens: Int = 2048,
)

data class ChatResponse(val text: String)

interface ConversationProvider : AiProvider {
    suspend fun sendMessage(messages: List<AiChatMessage>, options: ChatOptions = ChatOptions()): AiResult<ChatResponse>
}

/** Where a provider obtains its key. Backed by SecureCredentialManager in the app, a fixed value in tests. */
fun interface ApiKeySource {
    suspend fun apiKey(): AiResult<String>
}

/** [languageCode] is what Sarvam detected or was told (e.g. "hi-IN"); [languageProbability] only exists for automatic detection. */
data class TranscriptionResult(val text: String, val languageCode: String?, val languageProbability: Double?)

interface SpeechToTextProvider : AiProvider {
    /** [language] is a Sarvam STT code, or null / [AiLanguages.AUTO_DETECT] for automatic detection. */
    suspend fun transcribe(audio: java.io.File, language: String?, mode: String? = null): AiResult<TranscriptionResult>
}

/** Spoken audio. [mimeType] is what the bytes really are (WAV unless asked otherwise). */
class AudioResult(val bytes: ByteArray, val mimeType: String, val languageCode: String)

interface TextToSpeechProvider : AiProvider {
    suspend fun speak(text: String, language: String, speaker: String? = null): AiResult<AudioResult>
}
