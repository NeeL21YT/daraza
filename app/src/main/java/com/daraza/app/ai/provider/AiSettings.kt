package com.daraza.app.ai.provider

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.daraza.app.ai.speech.RecognitionPreference
import com.daraza.app.ai.speech.SpeechLanguageChoice
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** Known Gemini models. The identifier is configuration: it is read from settings at request time and never hard-coded elsewhere. */
object GeminiModels {
    const val DEFAULT = "gemini-3.8-flash"
    val presets: List<String> = listOf("gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.5-flash-lite")

    /** Model ids go into a URL path: allow only the characters real ids use. */
    fun isValidId(id: String) = Regex("[a-z0-9][a-z0-9._-]{1,63}").matches(id)

    fun fallbackModelsFor(primary: String): List<String> {
        val clean = primary.trim()
        return presets.filter { it != clean }
    }
}

data class VoicePreferences(
    /** The language the assistant replies in. */
    val replyLanguage: String = AiLanguages.default.code,
    /** `unknown` (automatic), `hi-en` (real हिन्दी + English), `hinglish` (Romanized Hindi + English), or a language tag such as `hi-IN`. */
    val speechLanguage: String = SpeechLanguageChoice.HINDI_ENGLISH,
    /** Who turns speech into text. */
    val recognition: RecognitionPreference = RecognitionPreference.AUTOMATIC,
    /** Off by default. When on, Sarvam may be used if this phone's own recognition cannot do the job, which uploads the recording to Sarvam. */
    val allowSarvamFallback: Boolean = false,
    val voiceInputEnabled: Boolean = true,
    val spokenResponses: Boolean = false,
    /** Blank = the voice model's own default speaker. */
    val speaker: String = "",
)

data class ProviderState(val status: ProviderStatus = ProviderStatus.NOT_CONFIGURED, val testedAtMillis: Long? = null)

data class AiSettings(
    val chatProvider: ChatProvider = ChatProvider.LOCAL,
    val activeLocalModelId: String? = null,
    val localModelAutoLoadDisabled: Boolean = false,
    val geminiModel: String = GeminiModels.DEFAULT,
    val geminiFallbackEnabled: Boolean = true,
    val voice: VoicePreferences = VoicePreferences(),
    val gemini: ProviderState = ProviderState(),
    val sarvam: ProviderState = ProviderState(),
) {
    fun state(provider: ProviderId) = if (provider == ProviderId.GEMINI) gemini else sarvam
    fun geminiFallbackModels(): List<String> = if (geminiFallbackEnabled) GeminiModels.fallbackModelsFor(geminiModel) else emptyList()
}

/** Non-secret AI configuration. API keys are NEVER stored here (see SecureCredentialManager). */
interface AiProviderSettings {
    val settings: Flow<AiSettings>
    suspend fun current(): AiSettings
    suspend fun setChatProvider(provider: ChatProvider)
    suspend fun setActiveLocalModelId(modelId: String?, disableAutoLoad: Boolean = false)
    suspend fun setGeminiModel(model: String)
    suspend fun setGeminiFallbackEnabled(enabled: Boolean)
    suspend fun setVoice(transform: (VoicePreferences) -> VoicePreferences)
    suspend fun setStatus(provider: ProviderId, status: ProviderStatus, testedAtMillis: Long? = null)
}

private val Context.aiSettingsStore: DataStore<Preferences> by preferencesDataStore(name = "ai_settings")

class DataStoreAiProviderSettings(private val store: DataStore<Preferences>) : AiProviderSettings {
    constructor(context: Context) : this(context.applicationContext.aiSettingsStore)

    private val model = stringPreferencesKey("gemini_model")
    private val chatProvider = stringPreferencesKey("chat_provider")
    private val activeLocalModel = stringPreferencesKey("active_local_model")
    private val localModelAutoDisabled = booleanPreferencesKey("local_model_auto_disabled")
    private val fallbackEnabled = booleanPreferencesKey("gemini_fallback_enabled")
    private val replyLang = stringPreferencesKey("reply_language")
    private val speechLang = stringPreferencesKey("speech_language")
    private val migratedHiEnDefault = booleanPreferencesKey("migrated_hi_en_default")
    private val voiceIn = booleanPreferencesKey("voice_input")
    private val spoken = booleanPreferencesKey("spoken_responses")
    private val speaker = stringPreferencesKey("speaker")
    private val recognition = stringPreferencesKey("recognition")
    private val sarvamFallback = booleanPreferencesKey("sarvam_fallback")
    private fun statusKey(p: ProviderId) = stringPreferencesKey("${p.name.lowercase()}_status")
    private fun testedKey(p: ProviderId) = longPreferencesKey("${p.name.lowercase()}_tested_at")

    override val settings: Flow<AiSettings> = store.data.map { p ->
        fun state(id: ProviderId) = ProviderState(
            status = p[statusKey(id)]?.let { s -> ProviderStatus.entries.firstOrNull { it.name == s } } ?: ProviderStatus.NOT_CONFIGURED,
            testedAtMillis = p[testedKey(id)],
        )
        val defaults = VoicePreferences()
        AiSettings(
            chatProvider = p[chatProvider]?.let { value -> ChatProvider.entries.firstOrNull { it.name == value } } ?: ChatProvider.LOCAL,
            activeLocalModelId = p[activeLocalModel]?.takeIf { it.isNotBlank() },
            localModelAutoLoadDisabled = p[localModelAutoDisabled] ?: false,
            geminiModel = p[model]?.takeIf(GeminiModels::isValidId) ?: GeminiModels.DEFAULT,
            geminiFallbackEnabled = p[fallbackEnabled] ?: true,
            voice = VoicePreferences(
                replyLanguage = p[replyLang]?.takeIf { AiLanguages.byCode(it) != null } ?: defaults.replyLanguage,
                speechLanguage = run {
                    val saved = p[speechLang]?.takeIf(SpeechLanguageChoice::isValid)
                    when {
                        saved == null -> defaults.speechLanguage
                        saved == SpeechLanguageChoice.HINGLISH && p[migratedHiEnDefault] != true -> defaults.speechLanguage
                        else -> saved
                    }
                },
                recognition = p[recognition]?.let { r -> RecognitionPreference.entries.firstOrNull { it.name == r } } ?: defaults.recognition,
                allowSarvamFallback = p[sarvamFallback] ?: defaults.allowSarvamFallback,
                voiceInputEnabled = p[voiceIn] ?: defaults.voiceInputEnabled,
                spokenResponses = p[spoken] ?: defaults.spokenResponses,
                speaker = p[speaker] ?: defaults.speaker,
            ),
            gemini = state(ProviderId.GEMINI),
            sarvam = state(ProviderId.SARVAM),
        )
    }

    override suspend fun current(): AiSettings = settings.first()

    override suspend fun setChatProvider(provider: ChatProvider) {
        store.edit { it[chatProvider] = provider.name }
    }

    override suspend fun setActiveLocalModelId(modelId: String?, disableAutoLoad: Boolean) {
        store.edit {
            if (modelId != null) it[activeLocalModel] = modelId else it.remove(activeLocalModel)
            it[localModelAutoDisabled] = disableAutoLoad
        }
    }

    override suspend fun setGeminiModel(model: String) {
        require(GeminiModels.isValidId(model)) { "Invalid model id" }
        store.edit { it[this.model] = model }
    }

    override suspend fun setGeminiFallbackEnabled(enabled: Boolean) {
        store.edit { it[fallbackEnabled] = enabled }
    }

    override suspend fun setVoice(transform: (VoicePreferences) -> VoicePreferences) {
        val v = transform(current().voice)
        store.edit {
            it[replyLang] = v.replyLanguage
            it[speechLang] = v.speechLanguage
            it[migratedHiEnDefault] = true
            it[recognition] = v.recognition.name
            it[sarvamFallback] = v.allowSarvamFallback
            it[voiceIn] = v.voiceInputEnabled
            it[spoken] = v.spokenResponses
            it[speaker] = v.speaker.trim().take(64)
        }
    }

    override suspend fun setStatus(provider: ProviderId, status: ProviderStatus, testedAtMillis: Long?) {
        store.edit {
            it[statusKey(provider)] = status.name
            if (testedAtMillis != null) it[testedKey(provider)] = testedAtMillis else it.remove(testedKey(provider))
        }
    }
}

class InMemoryAiProviderSettings(initial: AiSettings = AiSettings()) : AiProviderSettings {
    private val state = MutableStateFlow(initial)
    override val settings: Flow<AiSettings> = state
    override suspend fun current() = state.value
    override suspend fun setChatProvider(provider: ChatProvider) { state.value = state.value.copy(chatProvider = provider) }
    override suspend fun setActiveLocalModelId(modelId: String?, disableAutoLoad: Boolean) {
        state.value = state.value.copy(activeLocalModelId = modelId, localModelAutoLoadDisabled = disableAutoLoad)
    }
    override suspend fun setGeminiModel(model: String) { state.value = state.value.copy(geminiModel = model) }
    override suspend fun setGeminiFallbackEnabled(enabled: Boolean) { state.value = state.value.copy(geminiFallbackEnabled = enabled) }
    override suspend fun setVoice(transform: (VoicePreferences) -> VoicePreferences) {
        state.value = state.value.copy(voice = transform(state.value.voice))
    }
    override suspend fun setStatus(provider: ProviderId, status: ProviderStatus, testedAtMillis: Long?) {
        val s = ProviderState(status, testedAtMillis)
        state.value = if (provider == ProviderId.GEMINI) state.value.copy(gemini = s) else state.value.copy(sarvam = s)
    }
}
