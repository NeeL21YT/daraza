package com.daraza.app.ai.sarvam

/**
 * Bulbul v4 Flash speaker ids that the Sarvam docs name in their examples and persona list, grouped by the language in the id.
 * The docs do not promise which persona suits which language code, so this is a suggestion list: the default voice is always
 * available, a custom id can be typed, and a rejected speaker is reported to the user, never hidden.
 */
object SarvamVoices {
    val suggestions: Map<String, List<String>> = mapOf(
        "en-IN" to listOf("simran_en_customer", "neha_en_customer", "dev_en_conversational", "shubh_en_narration"),
        "hi-IN" to listOf("ritu_hi_customer", "shubh_hi_customer", "simran_hi_assistant", "ishita_hi_ads"),
        "bn-IN" to listOf("arnab_bn_conversation", "roopa_bn_conversational"),
    )

    fun forLanguage(code: String): List<String> = suggestions[code].orEmpty()
    fun isSafeId(id: String) = Regex("[a-z0-9_]{2,64}").matches(id)
}
