package com.daraza.app.ai

import com.daraza.app.ai.provider.AiLanguages

/** Chooses the language to SPEAK from the text actually being spoken, so a Hindi answer is never read with an English voice. */
object SpeechLanguage {
    fun forText(text: String, preferred: String): String {
        var devanagari = 0; var bengali = 0; var latin = 0
        for (c in text) when (Character.UnicodeScript.of(c.code)) {
            Character.UnicodeScript.DEVANAGARI -> devanagari++
            Character.UnicodeScript.BENGALI -> bengali++
            Character.UnicodeScript.LATIN -> latin++
            else -> Unit
        }
        return when {
            devanagari > latin && devanagari >= bengali -> "hi-IN"
            // Bengali and Assamese share a script; the user's preference decides between them.
            bengali > latin && bengali > devanagari -> if (preferred == "as-IN") "as-IN" else "bn-IN"
            latin > 0 && devanagari == 0 && bengali == 0 -> "en-IN"
            else -> AiLanguages.byCode(preferred)?.code ?: AiLanguages.default.code
        }
    }
}
