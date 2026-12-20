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

/** The speech language choices people can make. Hinglish uses Romanized Hindi+English; [HINDI_ENGLISH] prioritizes real हिन्दी (hi-IN) + English. */
object SpeechLanguageChoice {
    const val AUTO = AiLanguages.AUTO_DETECT
    const val HINDI_ENGLISH = "hi-en"
    const val HINGLISH = "hinglish"
    val ALL_TAGS = listOf("hi-IN", "en-IN", "bn-IN", "as-IN")

    /** The `EXTRA_LANGUAGE` for a choice, or null to let the service choose its own default. */
    fun primaryTag(choice: String, replyLanguage: String = "en-IN", preferredScriptTag: String? = null): String? = when (choice) {
        AUTO -> null
        HINDI_ENGLISH -> preferredScriptTag?.takeIf { it == "hi-IN" || it == "en-IN" } ?: if (replyLanguage == "hi-IN") "hi-IN" else "en-IN"
        HINGLISH -> if (replyLanguage == "hi-IN") "hi-IN" else "en-IN"
        else -> choice
    }

    /** Languages the service may detect or switch between (API 34+). Empty for a single fixed language. */
    fun allowedTags(choice: String, replyLanguage: String = "en-IN", preferredScriptTag: String? = null): List<String> = when (choice) {
        AUTO -> ALL_TAGS
        HINDI_ENGLISH -> if (primaryTag(choice, replyLanguage, preferredScriptTag) == "hi-IN") listOf("hi-IN", "en-IN") else listOf("en-IN", "hi-IN")
        HINGLISH -> if (replyLanguage == "hi-IN") listOf("hi-IN", "en-IN") else listOf("en-IN", "hi-IN")
        else -> emptyList()
    }

    fun isValid(choice: String) = choice == AUTO || choice == HINDI_ENGLISH || choice == HINGLISH || AiLanguages.byCode(choice)?.sarvamStt == true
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
    private const val MAX_BIASING_STRINGS = 100

    fun build(
        language: String,
        onDevice: Boolean,
        sdk: Int,
        packageName: String,
        replyLanguage: String = "en-IN",
        borrowerHints: List<String> = emptyList(),
        preferredScriptTag: String? = null,
    ): IntentSpec {
        val e = LinkedHashMap<String, Any>()
        e[RecognizerIntent.EXTRA_LANGUAGE_MODEL] = RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
        e[RecognizerIntent.EXTRA_PARTIAL_RESULTS] = true
        e[RecognizerIntent.EXTRA_MAX_RESULTS] = 3
        e[RecognizerIntent.EXTRA_CALLING_PACKAGE] = packageName
        SpeechLanguageChoice.primaryTag(language, replyLanguage, preferredScriptTag)?.let {
            e[RecognizerIntent.EXTRA_LANGUAGE] = it
            e[RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE] = it
        }
        if (onDevice) e[RecognizerIntent.EXTRA_PREFER_OFFLINE] = true

        // API 33: contextual hints (financial words + ledger borrower names), and never mask words (a name must never be starred out).
        if (sdk >= 33) {
            val hints = (FinancialVocabulary.hints + borrowerHints)
                .asSequence()
                .map { it.trim() }
                .filter { it.length >= 2 }
                .distinct()
                .take(MAX_BIASING_STRINGS)
                .toCollection(ArrayList())
            e[RecognizerIntent.EXTRA_BIASING_STRINGS] = hints
            e[RecognizerIntent.EXTRA_MASK_OFFENSIVE_WORDS] = false
        }
        // API 34: language detection and switching, only for modes that mix or auto-detect languages. Whether a given
        // recognition service honours them is up to that service. API 35's tuning extras (maximum switches, initial duration)
        // are deliberately NOT set: there is no measurement here that justifies any particular value.
        val allowed = SpeechLanguageChoice.allowedTags(language, replyLanguage, preferredScriptTag)
        if (sdk >= 34 && allowed.isNotEmpty()) {
            e[RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION] = true
            e[RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES] = ArrayList(allowed)
            e[RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH] = true
            e[RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES] = ArrayList(allowed)
        }
        return IntentSpec(e)
    }
}
