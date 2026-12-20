package com.daraza.app.feature.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.daraza.app.R
import com.daraza.app.ai.provider.AiLanguage
import com.daraza.app.ai.provider.AiLanguages
import com.daraza.app.ai.provider.AiSettings
import com.daraza.app.ai.sarvam.SarvamVoices
import com.daraza.app.ai.speech.LanguageAvailability
import com.daraza.app.ai.speech.LanguageSupport
import com.daraza.app.ai.speech.LanguageSupportRules
import com.daraza.app.ai.speech.RecognitionPreference
import com.daraza.app.ai.speech.SpeechCapabilities
import com.daraza.app.ai.speech.SpeechLanguageChoice
import com.daraza.app.ai.speech.SpeechProvider
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.common.LocalSnackbar
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.ScreenTopBar
import com.daraza.app.ui.components.SectionHeader
import kotlinx.coroutines.launch

@Composable
fun VoiceSettingsRoute(onBack: () -> Unit) {
    val ai = LocalAppContainer.current.ai
    val settings by ai.settings.settings.collectAsStateWithLifecycle(AiSettings())
    val present by ai.credentials.observePresent().collectAsStateWithLifecycle(emptySet())
    val scope = rememberCoroutineScope()
    val voice = settings.voice
    val reply = AiLanguages.byCode(voice.replyLanguage) ?: AiLanguages.default
    var caps by remember { mutableStateOf<SpeechCapabilities?>(null) }
    val provider = when (voice.recognition) {
        RecognitionPreference.PREFER_ON_DEVICE -> SpeechProvider.ANDROID_ON_DEVICE
        RecognitionPreference.SARVAM -> SpeechProvider.SARVAM
        else -> SpeechProvider.ANDROID_DEFAULT
    }
    var support by remember(provider) { mutableStateOf<LanguageSupport?>(null) }
    val engine = ai.nativeSpeech
    val snackbar = LocalSnackbar.current
    val downloadStarted = stringResource(R.string.ai_voice_download_started)
    val downloadFailed = stringResource(R.string.ai_voice_download_failed)
    LaunchedEffect(settings.gemini, settings.sarvam, present) { caps = ai.speechInput.capabilities() }
    // Android can list what a recognition service supports from API 33; before that the honest answer is "unknown".
    LaunchedEffect(provider) { support = if (provider == SpeechProvider.SARVAM) null else engine.probeSupport(provider, "hi-IN") }
    var customSpeaker by remember(voice.speaker) { mutableStateOf(if (voice.speaker in SarvamVoices.forLanguage(reply.code)) "" else voice.speaker) }

    Column(Modifier.fillMaxSize()) {
        ScreenTopBar(stringResource(R.string.ai_voice_title), onBack)
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal, vertical = Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.lg)) {
            item(key = "reply") {
                Column {
                    SectionHeader(stringResource(R.string.ai_voice_reply_language))
                    DarazaCard(Modifier.fillMaxWidth(), contentPadding = Spacing.xs) {
                        Column(Modifier.selectableGroup()) {
                            AiLanguages.settingsReplyLanguages.forEach { l ->
                                LanguageRow(l.englishName, l.nativeName, speakerNote(l), l.code == voice.replyLanguage) { scope.launch { ai.settings.setVoice { v -> v.copy(replyLanguage = l.code, speaker = "") } } }
                            }
                        }
                    }
                    Text(stringResource(R.string.ai_voice_reply_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.xs))
                }
            }
            item(key = "engine") {
                Column {
                    SectionHeader(stringResource(R.string.ai_voice_engine))
                    DarazaCard(Modifier.fillMaxWidth(), contentPadding = Spacing.xs) {
                        Column(Modifier.selectableGroup()) {
                            val c = caps
                            EngineRow(RecognitionPreference.AUTOMATIC, R.string.ai_voice_engine_auto, if (c == null) null else if (c.anyNativeAvailable) R.string.ai_voice_engine_auto_desc else R.string.ai_voice_engine_none, enabled = true, voice.recognition) { scope.launch { ai.settings.setVoice { v -> v.copy(recognition = it) } } }
                            EngineRow(RecognitionPreference.PREFER_ON_DEVICE, R.string.ai_voice_engine_on_device, if (c == null) null else if (c.onDeviceAvailable) R.string.ai_voice_engine_on_device_yes else R.string.ai_voice_engine_on_device_no, enabled = c?.onDeviceAvailable != false, voice.recognition) { scope.launch { ai.settings.setVoice { v -> v.copy(recognition = it) } } }
                            EngineRow(RecognitionPreference.PREFER_DEVICE_SERVICE, R.string.ai_voice_engine_service, if (c == null) null else if (c.defaultServiceAvailable) R.string.ai_voice_engine_service_yes else R.string.ai_voice_engine_service_no, enabled = c?.defaultServiceAvailable != false, voice.recognition) { scope.launch { ai.settings.setVoice { v -> v.copy(recognition = it) } } }
                            EngineRow(RecognitionPreference.SARVAM, R.string.ai_voice_engine_sarvam, if (c == null) null else if (c.sarvamConfigured) R.string.ai_voice_engine_sarvam_yes else R.string.ai_voice_engine_sarvam_no, enabled = c?.sarvamConfigured != false, voice.recognition) { scope.launch { ai.settings.setVoice { v -> v.copy(recognition = it) } } }
                        }
                    }
                    Text(stringResource(R.string.ai_voice_engine_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.xs))
                    if (caps?.sarvamConfigured == true) DarazaCard(Modifier.fillMaxWidth().padding(top = Spacing.xs)) {
                        SwitchRow(stringResource(R.string.ai_voice_fallback), stringResource(R.string.ai_voice_fallback_desc), voice.allowSarvamFallback) { on -> scope.launch { ai.settings.setVoice { v -> v.copy(allowSarvamFallback = on) } } }
                    }
                }
            }
            item(key = "listen") {
                Column {
                    SectionHeader(stringResource(R.string.ai_voice_speech_language))
                    DarazaCard(Modifier.fillMaxWidth(), contentPadding = Spacing.xs) {
                        Column(Modifier.selectableGroup()) {
                            val pick: (String) -> Unit = { code -> scope.launch { ai.settings.setVoice { v -> v.copy(speechLanguage = code) } } }
                            val hiEnDesc = if (provider == SpeechProvider.SARVAM || (caps?.sdkInt ?: 0) >= 34) {
                                R.string.ai_voice_hindi_english_auto_desc
                            } else {
                                R.string.ai_voice_hindi_english_desc
                            }
                            LanguageRow(stringResource(R.string.ai_voice_hindi_english), null, stringResource(hiEnDesc), voice.speechLanguage == SpeechLanguageChoice.HINDI_ENGLISH) { pick(SpeechLanguageChoice.HINDI_ENGLISH) }
                            LanguageRow(stringResource(R.string.ai_voice_hinglish), null, stringResource(R.string.ai_voice_hinglish_desc), voice.speechLanguage == SpeechLanguageChoice.HINGLISH) { pick(SpeechLanguageChoice.HINGLISH) }
                            LanguageRow(stringResource(R.string.ai_voice_auto), null, stringResource(if (provider == SpeechProvider.SARVAM) R.string.ai_voice_auto_desc else R.string.ai_voice_auto_desc_native), voice.speechLanguage == AiLanguages.AUTO_DETECT) { pick(AiLanguages.AUTO_DETECT) }
                            AiLanguages.settingsSpeechInputLanguages.forEach { l ->
                                val a = LanguageSupportRules.availability(provider, l.code, support)
                                val selected = voice.speechLanguage == l.code
                                // Only languages the chosen engine can do are offered (the selected one stays visible so it can be changed).
                                if (a != LanguageAvailability.UNSUPPORTED || selected) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) { LanguageRow(l.englishName, l.nativeName, stringResource(availabilityText(provider, a)), selected) { pick(l.code) } }
                                        if (a == LanguageAvailability.DOWNLOADABLE) OutlinedButton(onClick = { val ok = engine.triggerModelDownload(l.code); scope.launch { snackbar(if (ok) downloadStarted else downloadFailed) } }, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.ai_voice_download)) }
                                    }
                                }
                            }
                        }
                    }
                    Text(stringResource(R.string.ai_voice_language_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.xs))
                }
            }
            item(key = "toggles") {
                Column {
                    SectionHeader(stringResource(R.string.ai_voice_prefs))
                    DarazaCard(Modifier.fillMaxWidth()) {
                        SwitchRow(stringResource(R.string.ai_voice_input), stringResource(R.string.ai_voice_input_desc), voice.voiceInputEnabled) { on -> scope.launch { ai.settings.setVoice { v -> v.copy(voiceInputEnabled = on) } } }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SwitchRow(stringResource(R.string.ai_voice_spoken), stringResource(R.string.ai_voice_spoken_desc), voice.spokenResponses) { on -> scope.launch { ai.settings.setVoice { v -> v.copy(spokenResponses = on) } } }
                    }
                }
            }
            if (reply.sarvamTts) item(key = "speaker") {
                Column {
                    SectionHeader(stringResource(R.string.ai_voice_speaker))
                    DarazaCard(Modifier.fillMaxWidth(), contentPadding = Spacing.xs) {
                        Column(Modifier.selectableGroup()) {
                            LanguageRow(stringResource(R.string.ai_voice_speaker_default), null, stringResource(R.string.ai_voice_speaker_default_desc), voice.speaker.isBlank()) { scope.launch { ai.settings.setVoice { v -> v.copy(speaker = "") } } }
                            SarvamVoices.forLanguage(reply.code).forEach { id ->
                                LanguageRow(id, null, null, voice.speaker == id) { scope.launch { ai.settings.setVoice { v -> v.copy(speaker = id) } } }
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Column(Modifier.padding(Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                            OutlinedTextField(
                                value = customSpeaker, onValueChange = { customSpeaker = it.trim().lowercase().take(64) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                                label = { Text(stringResource(R.string.ai_voice_speaker_custom)) }, supportingText = { Text(stringResource(R.string.ai_voice_speaker_custom_hint)) },
                                isError = customSpeaker.isNotEmpty() && !SarvamVoices.isSafeId(customSpeaker),
                            )
                            OutlinedButton(
                                onClick = { scope.launch { ai.settings.setVoice { v -> v.copy(speaker = customSpeaker) } } },
                                enabled = SarvamVoices.isSafeId(customSpeaker) && customSpeaker != voice.speaker,
                                modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget),
                            ) { Text(stringResource(R.string.ai_voice_speaker_use)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun speakerNote(l: AiLanguage): String = stringResource(if (l.sarvamTts) R.string.ai_voice_spoken_sarvam else R.string.ai_voice_spoken_device)

@Composable
private fun LanguageRow(title: String, nativeName: String?, description: String?, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().defaultMinSize(minHeight = Size.minTouchTarget).selectable(selected = selected, onClick = onSelect, role = Role.RadioButton).padding(horizontal = Spacing.sm, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.weight(1f)) {
            Text(if (nativeName != null && nativeName != title) "$title · $nativeName" else title, style = MaterialTheme.typography.bodyLarge)
            if (description != null) Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SwitchRow(title: String, description: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().defaultMinSize(minHeight = Size.minTouchTarget).toggleable(value = checked, onValueChange = onChange, role = Role.Switch).padding(vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

private fun availabilityText(provider: SpeechProvider, a: LanguageAvailability): Int = when (a) {
    LanguageAvailability.AVAILABLE -> if (provider == SpeechProvider.SARVAM) R.string.ai_voice_lang_sarvam else R.string.ai_voice_lang_available
    LanguageAvailability.INSTALLED_ON_DEVICE -> R.string.ai_voice_lang_installed
    LanguageAvailability.DOWNLOADABLE -> R.string.ai_voice_lang_download
    LanguageAvailability.UNKNOWN -> R.string.ai_voice_lang_unknown
    LanguageAvailability.UNSUPPORTED -> R.string.ai_voice_lang_unsupported
}

@Composable
private fun EngineRow(value: RecognitionPreference, title: Int, description: Int?, enabled: Boolean, selected: RecognitionPreference, onSelect: (RecognitionPreference) -> Unit) {
    Row(
        Modifier.fillMaxWidth().defaultMinSize(minHeight = Size.minTouchTarget).selectable(selected = selected == value, enabled = enabled || selected == value, onClick = { onSelect(value) }, role = Role.RadioButton).padding(horizontal = Spacing.sm, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        RadioButton(selected = selected == value, onClick = null, enabled = enabled || selected == value)
        Column(Modifier.weight(1f)) {
            Text(stringResource(title), style = MaterialTheme.typography.bodyLarge, color = if (enabled || selected == value) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
            if (description != null) Text(stringResource(description), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
