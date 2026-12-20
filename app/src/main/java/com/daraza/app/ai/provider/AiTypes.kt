package com.daraza.app.ai.provider

/** The two independent AI services Daraza can use. Each has its own key, status and failure modes. */
enum class ProviderId(val displayName: String) {
    /** Conversation and understanding only. */
    GEMINI("Google Gemini"),

    /** Speech-to-text and text-to-speech only. Never used for chat or reasoning. */
    SARVAM("Sarvam AI"),
}

/** Providers that can handle assistant chat. Sarvam remains a speech-only integration. */
enum class ChatProvider { GEMINI, LOCAL }

/** What the user sees for a provider. [CONNECTED] is only ever set by a successful connection test, never by saving a key. */
enum class ProviderStatus { NOT_CONFIGURED, CONFIGURED, CONNECTED, CONNECTION_FAILED, INVALID_KEY, TEMPORARILY_UNAVAILABLE, KEY_UNRECOVERABLE }

/** A failure from a provider, already classified so screens can show a precise, kind message. Never contains a key or user content. */
sealed interface AiError {
    val retryable: Boolean

    data object NotConfigured : AiError { override val retryable = false }
    data object InvalidApiKey : AiError { override val retryable = false }
    data object KeyUnrecoverable : AiError { override val retryable = false }
    data object QuotaExceeded : AiError { override val retryable = false }
    data class RateLimited(val retryAfterSeconds: Long?) : AiError { override val retryable = true }
    data object ModelUnavailable : AiError { override val retryable = false }
    data object Network : AiError { override val retryable = true }
    data object Timeout : AiError { override val retryable = true }
    data class Server(val httpStatus: Int) : AiError { override val retryable = true }
    data object InvalidResponse : AiError { override val retryable = true }
    data object ContentBlocked : AiError { override val retryable = false }
    data class UnsupportedRequest(val detail: String) : AiError { override val retryable = false }
    data object UnsupportedLanguage : AiError { override val retryable = false }
    data object UnsupportedAudio : AiError { override val retryable = false }
    data object AudioTooLong : AiError { override val retryable = false }
    data object EmptyAudio : AiError { override val retryable = false }
    data object Cancelled : AiError { override val retryable = false }
}

sealed interface AiResult<out T> {
    data class Success<T>(val value: T) : AiResult<T>
    data class Failure(val error: AiError) : AiResult<Nothing>

    fun valueOrNull(): T? = (this as? Success)?.value
    fun errorOrNull(): AiError? = (this as? Failure)?.error
}

/** Result of a live connection test: only [Connected] may flip a provider to CONNECTED. */
sealed interface ConnectionResult {
    data object Connected : ConnectionResult
    data class Failed(val error: AiError) : ConnectionResult
}

fun ConnectionResult.toStatus(): ProviderStatus = when (this) {
    ConnectionResult.Connected -> ProviderStatus.CONNECTED
    is ConnectionResult.Failed -> when (error) {
        AiError.InvalidApiKey -> ProviderStatus.INVALID_KEY
        AiError.KeyUnrecoverable -> ProviderStatus.KEY_UNRECOVERABLE
        AiError.NotConfigured -> ProviderStatus.NOT_CONFIGURED
        AiError.QuotaExceeded, is AiError.RateLimited, is AiError.Server, AiError.ModelUnavailable -> ProviderStatus.TEMPORARILY_UNAVAILABLE
        else -> ProviderStatus.CONNECTION_FAILED
    }
}

interface AiProvider {
    suspend fun testConnection(): ConnectionResult
}
