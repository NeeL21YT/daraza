package com.daraza.app.ai.speech

import android.speech.SpeechRecognizer

/** Translates Android's integer error codes. The constants are compile-time values, so this is safe on every Android version. */
object SpeechErrors {
    fun fromNative(code: Int): SpeechError = when (code) {
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_NETWORK -> SpeechError.Network
        SpeechRecognizer.ERROR_AUDIO -> SpeechError.Audio
        SpeechRecognizer.ERROR_SERVER -> SpeechError.Server
        SpeechRecognizer.ERROR_CLIENT -> SpeechError.Client
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> SpeechError.SpeechTimeout
        SpeechRecognizer.ERROR_NO_MATCH -> SpeechError.NoMatch
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> SpeechError.Busy
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> SpeechError.PermissionDenied
        SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> SpeechError.TooManyRequests
        SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> SpeechError.ServiceDisconnected
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> SpeechError.LanguageNotSupported
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> SpeechError.LanguageUnavailable
        SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT, SpeechRecognizer.ERROR_CANNOT_LISTEN_TO_DOWNLOAD_EVENTS -> SpeechError.ServiceUnavailable
        else -> SpeechError.Unknown(code)
    }
}
