package com.daraza.app.ai.security

import com.daraza.app.ai.provider.ProviderId

/** The outcome of a device authentication prompt (fingerprint, other biometrics or the screen lock). */
sealed interface BiometricOutcome {
    data object Success : BiometricOutcome
    /** The user dismissed the prompt. Nothing is revealed and no error is shown. */
    data object Cancelled : BiometricOutcome
    /** The user chose "Use Daraza PIN" in the prompt. */
    data object UsePin : BiometricOutcome
    data class LockedOut(val permanent: Boolean) : BiometricOutcome
    /** No hardware, nothing enrolled, or no screen lock set. */
    data object Unavailable : BiometricOutcome
    data class Failed(val code: Int) : BiometricOutcome
}

sealed interface RevealResult {
    /** The key. Callers must keep it in memory only briefly. */
    data class Revealed(val key: String) : RevealResult {
        override fun toString() = "Revealed(key=<redacted>)"
    }
    data object NotAuthenticated : RevealResult
    data class WrongPin(val attemptsLeft: Int) : RevealResult
    data class PinLockedOut(val remainingSeconds: Long) : RevealResult
    data object NoPinSet : RevealResult
    data object NothingStored : RevealResult
    data object Unrecoverable : RevealResult
}

/**
 * Reveal and copy are the only operations that put a saved key in front of the user, and each requires an authentication
 * proof passed to this service: a successful device prompt OR the correct Daraza PIN. There is no other way to a key.
 */
class CredentialRevealService(
    private val credentials: SecureCredentialManager,
    private val pin: PinManager,
) {
    suspend fun revealWithDeviceAuth(provider: ProviderId, outcome: BiometricOutcome): RevealResult =
        if (outcome == BiometricOutcome.Success) read(provider) else RevealResult.NotAuthenticated

    suspend fun revealWithPin(provider: ProviderId, enteredPin: String): RevealResult =
        when (val check = pin.verify(enteredPin)) {
            PinCheck.Correct -> read(provider)
            PinCheck.NotSet -> RevealResult.NoPinSet
            is PinCheck.Wrong -> RevealResult.WrongPin(check.attemptsLeft)
            is PinCheck.LockedOut -> RevealResult.PinLockedOut(check.remainingSeconds)
        }

    private suspend fun read(provider: ProviderId): RevealResult = when (val l = credentials.load(provider)) {
        is CredentialLoad.Present -> RevealResult.Revealed(l.key)
        CredentialLoad.Missing -> RevealResult.NothingStored
        CredentialLoad.Unrecoverable -> RevealResult.Unrecoverable
    }
}
