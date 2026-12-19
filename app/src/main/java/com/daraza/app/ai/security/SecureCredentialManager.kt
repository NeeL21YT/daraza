package com.daraza.app.ai.security

import com.daraza.app.ai.provider.ProviderId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface CredentialLoad {
    data object Missing : CredentialLoad
    data class Present(val key: String) : CredentialLoad {
        /** Never print a key, even by accident. */
        override fun toString() = "Present(key=<redacted>)"
    }
    /** Stored data exists but cannot be recovered (corrupt, key gone or invalidated). The user must enter the key again. */
    data object Unrecoverable : CredentialLoad
}

sealed interface SaveResult {
    data object Saved : SaveResult
    data class Rejected(val reason: KeyProblem) : SaveResult
    data object StorageFailed : SaveResult
}

enum class KeyProblem { EMPTY, TOO_SHORT, TOO_LONG, INVALID_CHARACTERS }

/**
 * The only component that ever turns an API key into ciphertext and back. Keys are never written anywhere in plaintext,
 * and there is deliberately NO plaintext fallback: if encryption is impossible the save fails and nothing is stored.
 * Reading a key for an API request is allowed without user authentication; showing or copying it is gated elsewhere
 * (see [CredentialRevealService]).
 */
class SecureCredentialManager(
    private val cipher: CredentialCipher,
    private val store: CredentialBlobStore,
) {
    private val lock = Mutex()

    fun observePresent(): Flow<Set<ProviderId>> = store.observePresent()

    suspend fun save(provider: ProviderId, rawKey: String): SaveResult {
        val key = normalize(rawKey)
        validate(key)?.let { return SaveResult.Rejected(it) }
        return lock.withLock {
            try {
                val blob = cipher.encrypt(key.toByteArray(Charsets.UTF_8), aad(provider))
                store.put(provider, blob)
                SaveResult.Saved
            } catch (_: CredentialUnrecoverableException) {
                SaveResult.StorageFailed
            } catch (_: Exception) {
                SaveResult.StorageFailed
            }
        }
    }

    suspend fun load(provider: ProviderId): CredentialLoad = lock.withLock {
        val blob = store.get(provider) ?: return@withLock CredentialLoad.Missing
        try {
            CredentialLoad.Present(String(cipher.decrypt(blob, aad(provider)), Charsets.UTF_8))
        } catch (_: CredentialUnrecoverableException) {
            CredentialLoad.Unrecoverable
        }
    }

    /** `AIza••••••••••••abcd`: first four and last four characters; shorter keys are fully masked. Computed in memory only. */
    suspend fun maskedPreview(provider: ProviderId): String? = when (val l = load(provider)) {
        is CredentialLoad.Present -> mask(l.key)
        else -> null
    }

    suspend fun delete(provider: ProviderId) = lock.withLock {
        store.remove(provider)
        if (ProviderId.entries.none { store.get(it) != null }) cipher.deleteKey()
    }

    companion object {
        fun aad(provider: ProviderId): ByteArray = "daraza.credential.v1:${provider.name}".toByteArray(Charsets.UTF_8)

        /** Pasted keys often carry spaces, newlines or surrounding quotes. */
        fun normalize(raw: String): String = raw.trim().trim('"', '\'', '`').trim()

        fun validate(key: String): KeyProblem? = when {
            key.isEmpty() -> KeyProblem.EMPTY
            key.length < 8 -> KeyProblem.TOO_SHORT
            key.length > 512 -> KeyProblem.TOO_LONG
            key.any { it.isWhitespace() || it.isISOControl() || it.code > 126 } -> KeyProblem.INVALID_CHARACTERS
            else -> null
        }

        fun mask(key: String): String =
            if (key.length < 16) "•".repeat(key.length.coerceAtLeast(8)) else key.take(4) + "•".repeat(12) + key.takeLast(4)
    }
}
