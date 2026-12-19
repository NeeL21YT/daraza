package com.daraza.app.ai.security

import android.content.Context
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/** Wraps `BiometricPrompt`. Kept behind an interface so the reveal flow is testable without a device. */
interface DeviceAuthenticator {
    fun isAvailable(): Boolean
    suspend fun authenticate(activity: FragmentActivity, title: String, subtitle: String, usePinText: String?): BiometricOutcome
}

class AndroidBiometricAuthenticator(context: Context) : DeviceAuthenticator {
    private val manager = BiometricManager.from(context.applicationContext)

    /** API 30+: strong biometrics OR the screen lock. Older: strong biometrics only (the PIN option takes the negative button). */
    private val authenticators: Int =
        if (Build.VERSION.SDK_INT >= 30) BIOMETRIC_STRONG or DEVICE_CREDENTIAL else BIOMETRIC_STRONG

    override fun isAvailable(): Boolean = manager.canAuthenticate(authenticators) == BiometricManager.BIOMETRIC_SUCCESS

    override suspend fun authenticate(
        activity: FragmentActivity,
        title: String,
        subtitle: String,
        usePinText: String?,
    ): BiometricOutcome {
        if (!isAvailable()) return BiometricOutcome.Unavailable
        return suspendCancellableCoroutine { cont ->
            val prompt = BiometricPrompt(
                activity,
                ContextCompat.getMainExecutor(activity),
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        if (cont.isActive) cont.resume(BiometricOutcome.Success)
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        val outcome = when (errorCode) {
                            BiometricPrompt.ERROR_USER_CANCELED, BiometricPrompt.ERROR_CANCELED -> BiometricOutcome.Cancelled
                            BiometricPrompt.ERROR_NEGATIVE_BUTTON -> BiometricOutcome.UsePin
                            BiometricPrompt.ERROR_LOCKOUT -> BiometricOutcome.LockedOut(permanent = false)
                            BiometricPrompt.ERROR_LOCKOUT_PERMANENT -> BiometricOutcome.LockedOut(permanent = true)
                            BiometricPrompt.ERROR_NO_BIOMETRICS, BiometricPrompt.ERROR_HW_NOT_PRESENT,
                            BiometricPrompt.ERROR_HW_UNAVAILABLE, BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL,
                            -> BiometricOutcome.Unavailable
                            else -> BiometricOutcome.Failed(errorCode)
                        }
                        if (cont.isActive) cont.resume(outcome)
                    }
                    // onAuthenticationFailed (a non-matching finger) keeps the prompt open: nothing to do.
                },
            )
            val builder = BiometricPrompt.PromptInfo.Builder().setTitle(title).setSubtitle(subtitle).setAllowedAuthenticators(authenticators)
            // A negative button is only allowed when the screen lock is not an allowed authenticator.
            if (Build.VERSION.SDK_INT < 30) builder.setNegativeButtonText(usePinText ?: "Cancel")
            prompt.authenticate(builder.build())
            cont.invokeOnCancellation { prompt.cancelAuthentication() }
        }
    }
}
