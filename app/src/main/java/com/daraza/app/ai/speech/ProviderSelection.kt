package com.daraza.app.ai.speech

/** Chooses who recognises speech, from the user's preference and what the phone actually offers. Pure logic, no Android. */
object ProviderSelection {
    data class Choice(val provider: SpeechProvider, val note: SpeechInputEvent.ProviderNote.Reason? = null)
    sealed interface Outcome {
        data class Use(val choice: Choice) : Outcome
        data class Refuse(val error: SpeechError) : Outcome
    }

    /**
     * Sarvam is only ever chosen when the user picked it, or when they switched on the clearly-labelled
     * "use Sarvam when this phone can't do it" fallback AND a key is saved. Audio is never uploaded by surprise.
     */
    fun choose(pref: RecognitionPreference, caps: SpeechCapabilities, allowSarvamFallback: Boolean): Outcome {
        val sarvamOk = caps.sarvamConfigured
        val sarvamFallback = if (allowSarvamFallback && sarvamOk) Choice(SpeechProvider.SARVAM) else null
        fun use(c: Choice) = Outcome.Use(c)
        return when (pref) {
            RecognitionPreference.SARVAM ->
                if (sarvamOk) use(Choice(SpeechProvider.SARVAM)) else Outcome.Refuse(SpeechError.SarvamNotConfigured)

            RecognitionPreference.AUTOMATIC -> when {
                caps.defaultServiceAvailable -> use(Choice(SpeechProvider.ANDROID_DEFAULT))
                caps.onDeviceAvailable -> use(Choice(SpeechProvider.ANDROID_ON_DEVICE))
                sarvamFallback != null -> use(sarvamFallback)
                else -> Outcome.Refuse(SpeechError.ServiceUnavailable)
            }

            RecognitionPreference.PREFER_ON_DEVICE -> when {
                caps.onDeviceAvailable -> use(Choice(SpeechProvider.ANDROID_ON_DEVICE))
                caps.defaultServiceAvailable -> use(Choice(SpeechProvider.ANDROID_DEFAULT, SpeechInputEvent.ProviderNote.Reason.ON_DEVICE_NOT_AVAILABLE))
                sarvamFallback != null -> use(sarvamFallback)
                else -> Outcome.Refuse(SpeechError.ServiceUnavailable)
            }

            RecognitionPreference.PREFER_DEVICE_SERVICE -> when {
                caps.defaultServiceAvailable -> use(Choice(SpeechProvider.ANDROID_DEFAULT))
                caps.onDeviceAvailable -> use(Choice(SpeechProvider.ANDROID_ON_DEVICE, SpeechInputEvent.ProviderNote.Reason.DEVICE_SERVICE_NOT_AVAILABLE))
                sarvamFallback != null -> use(sarvamFallback)
                else -> Outcome.Refuse(SpeechError.ServiceUnavailable)
            }
        }
    }
}
