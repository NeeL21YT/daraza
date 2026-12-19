package com.daraza.app.ai.speech

import android.speech.RecognizerIntent
import com.daraza.app.ai.provider.AiLanguages

/** Words that help a recognizer with money talk, in Roman and Devanagari spellings. Used only where the service supports hints. */
object FinancialVocabulary {
    val hints: List<String> = listOf(
        "rupees", "rupaye", "रुपये", "rupiya", "udhaar", "उधार", "udhar", "jama", "जमा", "baaki", "बाकी", "wapas", "वापस", "byaj", "byaaj", "ब्याज",
        "sood", "interest", "principal", "repayment", "loan", "monthly", "daily", "yearly", "borrower", "outstanding", "hazaar", "हज़ार", "lakh", "लाख",
        "percent", "प्रतिशत", "paisa", "पैसा", "diye", "दिए", "kiye", "किए", "dena", "देना",
    )
}

/** The speech language choices people can make. Hinglish is Hindi with English words mixed in. */
object SpeechLanguageChoice {
    const val AUTO = AiLanguages.AUTO_DETECT
    const val HINGLISH = "hinglish"
    val ALL_TAGS = listOf("hi-IN", "en-IN", "bn-IN", "as-IN")

    /** The `EXTRA_LANGUAGE` for a choice, or null to let the service choose its own default. */
    fun primaryTag(choice: String): String? = when (choice) {
        AUTO -> null
        HINGLISH -> "hi-IN"
        else -> choice
    }

    /** Languages the service may detect or switch between (API 34+). Empty for a single fixed language. */
    fun allowedTags(choice: String): List<String> = when (choice) {
        AUTO -> ALL_TAGS
        HINGLISH -> listOf("hi-IN", "en-IN")
        else -> emptyList()
    }

    fun isValid(choice: String) = choice == AUTO || choice == HINGLISH || AiLanguages.byCode(choice)?.sarvamStt == true
}

/**
 * The extras for one recognition request, as plain data, so exactly which extras are sent at each Android version can be tested
 * without a device. Each extra is added only when the running Android version defines it, and a recognition service that does
 * not understand an extra simply ignores it.
 */
data class IntentSpec(val extras: Map<String, Any>) {
    operator fun get(key: String) = extras[key]
    fun has(key: String) = extras.containsKey(key)
}

@android.annotation.SuppressLint("InlinedApi") // newer extras are plain string constants; each is added ONLY at or above the API level that defines it (tested per version)
object RecognizerIntentSpec {
    fun build(language: String, onDevice: Boolean, sdk: Int, packageName: String): IntentSpec {
        val e = LinkedHashMap<String, Any>()
        e[RecognizerIntent.EXTRA_LANGUAGE_MODEL] = RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
        e[RecognizerIntent.EXTRA_PARTIAL_RESULTS] = true
        e[RecognizerIntent.EXTRA_MAX_RESULTS] = 3
        e[RecognizerIntent.EXTRA_CALLING_PACKAGE] = packageName
        SpeechLanguageChoice.primaryTag(language)?.let {
            e[RecognizerIntent.EXTRA_LANGUAGE] = it
            e[RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE] = it
        }
        if (onDevice) e[RecognizerIntent.EXTRA_PREFER_OFFLINE] = true

        // API 33: contextual hints, and do not star out words (a borrower's name must never be altered).
        if (sdk >= 33) {
            e[RecognizerIntent.EXTRA_BIASING_STRINGS] = ArrayList(FinancialVocabulary.hints)
            e[RecognizerIntent.EXTRA_MASK_OFFENSIVE_WORDS] = false
        }
        // API 34: language detection and switching, only for modes that mix or auto-detect languages. Whether a given
        // recognition service honours them is up to that service. API 35's tuning extras (maximum switches, initial duration)
        // are deliberately NOT set: there is no measurement here that justifies any particular value.
        val allowed = SpeechLanguageChoice.allowedTags(language)
        if (sdk >= 34 && allowed.isNotEmpty()) {
            e[RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION] = true
            e[RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES] = ArrayList(allowed)
            e[RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH] = true
            e[RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES] = ArrayList(allowed)
        }
        return IntentSpec(e)
    }
}
