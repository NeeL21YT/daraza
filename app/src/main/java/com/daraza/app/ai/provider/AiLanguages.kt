package com.daraza.app.ai.provider

/**
 * One language and what each independent service supports. Gemini text, Sarvam speech-to-text and Sarvam text-to-speech are
 * SEPARATE capabilities: support in one never implies support in another (e.g. Assamese can be heard but not spoken by Sarvam).
 * Adding a language is one row here; nothing else needs to change.
 */
data class AiLanguage(
    val code: String,
    val englishName: String,
    val nativeName: String,
    val geminiText: Boolean,
    val sarvamStt: Boolean,
    val sarvamTts: Boolean,
    /** Locale used to look for an installed Android text-to-speech voice. */
    val androidLocaleTag: String,
)

object AiLanguages {
    const val AUTO_DETECT = "unknown"

    val all: List<AiLanguage> = listOf(
        AiLanguage("en-IN", "English", "English", geminiText = true, sarvamStt = true, sarvamTts = true, androidLocaleTag = "en-IN"),
        AiLanguage("hi-IN", "Hindi", "हिन्दी", geminiText = true, sarvamStt = true, sarvamTts = true, androidLocaleTag = "hi-IN"),
        AiLanguage("bn-IN", "Bengali", "বাংলা", geminiText = true, sarvamStt = true, sarvamTts = true, androidLocaleTag = "bn-IN"),
        AiLanguage("as-IN", "Assamese", "অসমীয়া", geminiText = true, sarvamStt = true, sarvamTts = false, androidLocaleTag = "as-IN"),
    )

    val default: AiLanguage = all.first()

    fun byCode(code: String?): AiLanguage? = all.firstOrNull { it.code.equals(code, ignoreCase = true) }

    private val settingsLanguageCodes = setOf("en-IN", "hi-IN")

    /** Languages the user can pick as the assistant's reply language (Gemini writes them). */
    val replyLanguages: List<AiLanguage> get() = all.filter { it.geminiText }

    /** Languages shown in Settings UI (English and Hindi only). */
    val settingsReplyLanguages: List<AiLanguage> get() = replyLanguages.filter { it.code in settingsLanguageCodes }

    /** Languages the user can choose for speech recognition. Automatic detection is offered separately. */
    val speechInputLanguages: List<AiLanguage> get() = all.filter { it.sarvamStt }

    /** Speech recognition languages shown in Settings UI (English and Hindi only). */
    val settingsSpeechInputLanguages: List<AiLanguage> get() = speechInputLanguages.filter { it.code in settingsLanguageCodes }

    /** Maps a language reported by Sarvam STT (e.g. "hi-IN") to a known language, or null. */
    fun fromDetected(code: String?): AiLanguage? = byCode(code)
}
