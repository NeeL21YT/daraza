package com.daraza.app.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.daraza.app.R
import com.daraza.app.ai.provider.ProviderId
import com.daraza.app.ai.provider.ProviderStatus
import com.daraza.app.ai.local.LocalCapabilityIssue
import com.daraza.app.ai.local.LocalInferenceCapability
import com.daraza.app.ai.local.LocalModelManager
import com.daraza.app.ai.local.LocalModelProfile
import com.daraza.app.ai.local.LocalModelState
import com.daraza.app.ai.local.LocalInferenceEngine
import com.daraza.app.ai.local.LocalInferenceState
import com.daraza.app.ai.provider.ChatProvider
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.core.platform.AppInfo
import com.daraza.app.data.backup.BackupService
import com.daraza.app.domain.model.AppLanguage
import com.daraza.app.domain.model.NotificationPreferences
import com.daraza.app.domain.model.TextSize
import com.daraza.app.domain.model.ThemeMode
import com.daraza.app.feature.ai.ProviderStatusBadge
import com.daraza.app.feature.notifications.reminderHourLabelRes
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.PillSegmentedTabs
import com.daraza.app.ui.components.SectionHeader
import com.daraza.app.ui.components.StatusBadgePill
import com.daraza.app.ui.components.TextRow
import com.daraza.app.ui.components.TintedCircleIcon
import com.daraza.app.ui.components.ValueRow
import com.daraza.app.ui.theme.DarazaTheme
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.map

@Composable
fun SettingsRoute(
    onOpenGemini: () -> Unit = {},
    onOpenSarvam: () -> Unit = {},
    onOpenVoice: () -> Unit = {},
    onOpenPin: () -> Unit = {},
    onOpenBackup: () -> Unit = {},
    onOpenImportExport: () -> Unit = {},
    onOpenNotifications: () -> Unit = {},
) {
    val container = LocalAppContainer.current
    val viewModel: SettingsViewModel = viewModel(
        factory = SettingsViewModel.factory(container.settingsRepository, container.ai),
    )
    val aiStatuses by viewModel.aiStatuses.collectAsStateWithLifecycle()
    val pinSet by viewModel.pinSet.collectAsStateWithLifecycle()
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val textSize by viewModel.textSize.collectAsStateWithLifecycle()
    val appLanguage by viewModel.appLanguage.collectAsStateWithLifecycle()
    val notificationPrefs by viewModel.notificationPreferences.collectAsStateWithLifecycle()
    val localModelStates by container.localModelManager.states.collectAsStateWithLifecycle()
    val aiSettings by container.ai.settings.settings.collectAsStateWithLifecycle(initialValue = com.daraza.app.ai.provider.AiSettings())
    val chatProvider = aiSettings.chatProvider
    val activeLocalModelId = aiSettings.activeLocalModelId
    val settingsScope = rememberCoroutineScope()
    val appInfo = remember { AppInfo.current() }
    SettingsScreen(
        themeMode = themeMode,
        textSize = textSize,
        appLanguage = appLanguage,
        notificationPrefs = notificationPrefs,
        appInfo = appInfo,
        onThemeSelected = viewModel::onThemeSelected,
        onTextSizeSelected = viewModel::onTextSizeSelected,
        onAppLanguageSelected = viewModel::onAppLanguageSelected,
        aiStatuses = aiStatuses,
        pinSet = pinSet,
        onOpenGemini = onOpenGemini,
        onOpenSarvam = onOpenSarvam,
        onOpenVoice = onOpenVoice,
        onOpenPin = onOpenPin,
        onOpenBackup = onOpenBackup,
        onOpenImportExport = onOpenImportExport,
        onOpenNotifications = onOpenNotifications,
        backupService = container.backupService,
        localModelManager = container.localModelManager,
        localModelStates = localModelStates,
        localInferenceEngine = container.localInferenceEngine,
        chatProvider = chatProvider,
        activeLocalModelId = activeLocalModelId,
        geminiReady = aiStatuses[ProviderId.GEMINI] in setOf(ProviderStatus.CONFIGURED, ProviderStatus.CONNECTED),
        onChatProviderSelected = { provider ->
            settingsScope.launch {
                container.ai.settings.setChatProvider(provider)
                if (provider == ChatProvider.LOCAL) {
                    container.localInferenceEngine.restoreSavedModel(container.localModelManager, container.ai.settings)
                }
            }
        },
        onLocalModelSelected = { modelId, disableAutoLoad ->
            settingsScope.launch {
                container.ai.settings.setActiveLocalModelId(modelId, disableAutoLoad)
            }
        },
    )
}

@Composable
fun SettingsScreen(
    themeMode: ThemeMode,
    textSize: TextSize,
    appInfo: AppInfo,
    onThemeSelected: (ThemeMode) -> Unit,
    onTextSizeSelected: (TextSize) -> Unit,
    appLanguage: AppLanguage = AppLanguage.Default,
    onAppLanguageSelected: (AppLanguage) -> Unit = {},
    notificationPrefs: NotificationPreferences = NotificationPreferences(),
    aiStatuses: Map<ProviderId, ProviderStatus> = emptyMap(),
    pinSet: Boolean = false,
    onOpenGemini: () -> Unit = {},
    onOpenSarvam: () -> Unit = {},
    onOpenVoice: () -> Unit = {},
    onOpenPin: () -> Unit = {},
    onOpenBackup: () -> Unit = {},
    onOpenImportExport: () -> Unit = {},
    onOpenNotifications: () -> Unit = {},
    backupService: BackupService? = null,
    localModelManager: LocalModelManager? = null,
    localModelStates: Map<LocalModelProfile, LocalModelState> = emptyMap(),
    localInferenceEngine: LocalInferenceEngine? = null,
    chatProvider: ChatProvider = ChatProvider.LOCAL,
    activeLocalModelId: String? = null,
    geminiReady: Boolean = false,
    onChatProviderSelected: (ChatProvider) -> Unit = {},
    onLocalModelSelected: (String?, Boolean) -> Unit = { _, _ -> },
) {
    val ext = DarazaTheme.colors
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal, vertical = Spacing.md),
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        item(key = "title") {
            Text(
                text = stringResource(R.string.settings_title),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.semantics { heading() },
            )
        }

        if (backupService != null) {
            item(key = "account_data") {
                Column {
                    SectionHeader(stringResource(R.string.settings_account_data))
                    DarazaCard(modifier = Modifier.fillMaxWidth(), contentPadding = Spacing.xs) {
                        SettingsIconNavRow(
                            icon = painterResource(R.drawable.ic_cloud_backup),
                            title = stringResource(R.string.settings_backup_row_title),
                            description = stringResource(R.string.settings_backup_row_subtitle),
                            onClick = onOpenBackup,
                            tag = "settings_backup",
                        )
                        HorizontalDivider(color = ext.hairlineBorder)
                        SettingsIconNavRow(
                            icon = painterResource(R.drawable.ic_receipt),
                            title = stringResource(R.string.settings_import_export_title),
                            description = stringResource(R.string.settings_import_export_sub),
                            onClick = onOpenImportExport,
                            tag = "settings_import_export",
                        )
                    }
                }
            }
        }

        item(key = "preferences") {
            Column {
                SectionHeader(stringResource(R.string.settings_preferences))
                DarazaCard(modifier = Modifier.fillMaxWidth(), contentPadding = Spacing.xs) {
                    DropdownPreferenceRow(
                        icon = painterResource(R.drawable.ic_palette),
                        title = stringResource(R.string.settings_appearance),
                        subtitle = stringResource(R.string.settings_appearance_sub),
                        selectedLabel = stringResource(themeLabel(themeMode)),
                        options = ThemeMode.entries,
                        optionLabel = { stringResource(themeLabel(it)) },
                        selectedOption = themeMode,
                        onSelected = onThemeSelected,
                    )
                    HorizontalDivider(color = ext.hairlineBorder)
                    DropdownPreferenceRow(
                        icon = painterResource(R.drawable.ic_language),
                        title = stringResource(R.string.settings_text_size),
                        subtitle = stringResource(R.string.settings_text_size_sub),
                        selectedLabel = stringResource(textSizeLabel(textSize)),
                        options = TextSize.entries,
                        optionLabel = { stringResource(textSizeLabel(it)) },
                        selectedOption = textSize,
                        onSelected = onTextSizeSelected,
                    )
                    HorizontalDivider(color = ext.hairlineBorder)
                    Row(
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = Size.minTouchTarget).padding(horizontal = Spacing.xs, vertical = Spacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    ) {
                        TintedCircleIcon(painterResource(R.drawable.ic_rupee), containerColor = ext.mintTile, contentColor = ext.onMintTile, size = 36.dp, iconSize = 18.dp)
                        ValueRow(stringResource(R.string.pref_currency), stringResource(R.string.pref_currency_value), modifier = Modifier.weight(1f))
                    }
                    HorizontalDivider(color = ext.hairlineBorder)
                    SettingsIconNavRow(
                        icon = painterResource(R.drawable.ic_language),
                        title = stringResource(R.string.pref_regional),
                        description = stringResource(R.string.pref_regional_value),
                        onClick = onOpenVoice,
                        tag = "settings_regional",
                    )
                    HorizontalDivider(color = ext.hairlineBorder)
                    val notifDesc = if (notificationPrefs.enabled) {
                        stringResource(
                            R.string.settings_notifications_sub_on,
                            stringResource(reminderHourLabelRes(notificationPrefs.reminderHour)),
                        )
                    } else {
                        stringResource(R.string.settings_notifications_sub_off)
                    }
                    SettingsIconNavRow(
                        icon = painterResource(R.drawable.ic_bell),
                        title = stringResource(R.string.settings_notifications_title),
                        description = notifDesc,
                        onClick = onOpenNotifications,
                        tag = "settings_notifications",
                    )
                }
            }
        }

        item(key = "app_language") {
            Column {
                SectionHeader(stringResource(R.string.settings_app_language))
                DarazaCard(modifier = Modifier.fillMaxWidth(), contentPadding = Spacing.sm) {
                    PillSegmentedTabs(
                        options = AppLanguage.entries,
                        selected = appLanguage,
                        label = { stringResource(if (it == AppLanguage.HINDI) R.string.app_lang_hindi else R.string.app_lang_english) },
                        onSelected = onAppLanguageSelected,
                    )
                }
            }
        }

        item(key = "ai") {
            Column {
                SectionHeader(stringResource(R.string.settings_ai))
                DarazaCard(modifier = Modifier.fillMaxWidth(), contentPadding = Spacing.xs) {
                    SettingsIconNavRow(
                        icon = painterResource(R.drawable.ic_sparkles),
                        title = stringResource(R.string.ai_gemini_name),
                        description = stringResource(R.string.ai_gemini_row_desc),
                        status = aiStatuses[ProviderId.GEMINI],
                        onClick = onOpenGemini,
                        tag = "settings_gemini",
                    )
                    HorizontalDivider(color = ext.hairlineBorder)
                    SettingsIconNavRow(
                        icon = painterResource(R.drawable.ic_mic),
                        title = stringResource(R.string.ai_sarvam_name),
                        description = stringResource(R.string.ai_sarvam_row_desc),
                        status = aiStatuses[ProviderId.SARVAM],
                        onClick = onOpenSarvam,
                        tag = "settings_sarvam",
                    )
                    HorizontalDivider(color = ext.hairlineBorder)
                    SettingsIconNavRow(
                        icon = painterResource(R.drawable.ic_language),
                        title = stringResource(R.string.ai_voice_title),
                        description = stringResource(R.string.ai_voice_row_desc),
                        onClick = onOpenVoice,
                        tag = "settings_voice",
                    )
                    HorizontalDivider(color = ext.hairlineBorder)
                    SettingsIconNavRow(
                        icon = painterResource(R.drawable.ic_key),
                        title = stringResource(R.string.ai_pin_screen_title),
                        description = stringResource(if (pinSet) R.string.ai_pin_row_set else R.string.ai_pin_row_unset),
                        onClick = onOpenPin,
                        tag = "settings_pin",
                    )
                }
                if (localModelManager != null) {
                    LocalAiDownloadCard(localModelManager, localModelStates, localInferenceEngine, chatProvider, activeLocalModelId, geminiReady, onChatProviderSelected, onLocalModelSelected)
                }
            }
        }

        item(key = "privacy") {
            Column {
                SectionHeader(stringResource(R.string.settings_privacy))
                DarazaCard(modifier = Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        TintedCircleIcon(painterResource(R.drawable.ic_shield_lock), containerColor = ext.mintTile, contentColor = ext.onMintTile, size = 36.dp, iconSize = 18.dp)
                        TextRow(stringResource(R.string.privacy_local_title), stringResource(R.string.privacy_local_body), modifier = Modifier.weight(1f))
                    }
                    HorizontalDivider(color = ext.hairlineBorder)
                    TextRow(stringResource(R.string.privacy_offline_title), stringResource(R.string.privacy_offline_body))
                    HorizontalDivider(color = ext.hairlineBorder)
                    TextRow(stringResource(R.string.privacy_no_account_title), stringResource(R.string.privacy_no_account_body))
                }
            }
        }

        item(key = "about") {
            Column {
                SectionHeader(stringResource(R.string.settings_about))
                DarazaCard(modifier = Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        TintedCircleIcon(rememberVectorPainter(Icons.Filled.Info), containerColor = ext.mintTile, contentColor = ext.onMintTile, size = 36.dp, iconSize = 18.dp)
                        ValueRow(stringResource(R.string.about_application), stringResource(R.string.app_name), modifier = Modifier.weight(1f))
                    }
                    HorizontalDivider(color = ext.hairlineBorder)
                    ValueRow(
                        stringResource(R.string.about_version),
                        stringResource(R.string.about_version_value, appInfo.versionName, appInfo.versionCode),
                    )
                    HorizontalDivider(color = ext.hairlineBorder)
                    ValueRow(
                        stringResource(R.string.about_build),
                        stringResource(R.string.about_build_value, appInfo.buildType.replaceFirstChar { it.uppercase() }),
                    )
                    HorizontalDivider(color = ext.hairlineBorder)
                    TextRow(stringResource(R.string.about_product), stringResource(R.string.about_product_value))
                    Text(
                        text = stringResource(R.string.tagline),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = Spacing.xs),
                    )
                }
            }
        }
    }
}

private fun themeLabel(mode: ThemeMode): Int = when (mode) {
    ThemeMode.SYSTEM -> R.string.theme_system
    ThemeMode.LIGHT -> R.string.theme_light
    ThemeMode.DARK -> R.string.theme_dark
}

private fun textSizeLabel(size: TextSize): Int = when (size) {
    TextSize.STANDARD -> R.string.text_size_standard
    TextSize.LARGE -> R.string.text_size_large
    TextSize.EXTRA_LARGE -> R.string.text_size_extra_large
}

@Composable
private fun <T> DropdownPreferenceRow(
    icon: Painter,
    title: String,
    subtitle: String,
    selectedLabel: String,
    options: List<T>,
    optionLabel: @Composable (T) -> String,
    selectedOption: T,
    onSelected: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val ext = DarazaTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = Size.minTouchTarget)
            .clickable { expanded = true }
            .padding(horizontal = Spacing.xs, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        TintedCircleIcon(icon, containerColor = ext.mintTile, contentColor = ext.onMintTile, size = 36.dp, iconSize = 18.dp)
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Box {
            Surface(
                shape = RoundedCornerShape(50),
                color = ext.segmentedTrack,
                border = BorderStroke(1.dp, ext.hairlineBorder),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = Spacing.sm, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(selectedLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                options.forEach { option ->
                    val label = optionLabel(option)
                    DropdownMenuItem(
                        text = { Text(label) },
                        trailingIcon = { if (option == selectedOption) Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary) },
                        onClick = { onSelected(option); expanded = false },
                    )
                }
            }
        }
    }
}

@Composable
private fun LocalAiDownloadCard(
    manager: LocalModelManager,
    states: Map<LocalModelProfile, LocalModelState>,
    inferenceEngine: LocalInferenceEngine?,
    chatProvider: ChatProvider,
    activeLocalModelId: String?,
    @Suppress("UNUSED_PARAMETER") geminiReady: Boolean,
    onChatProviderSelected: (ChatProvider) -> Unit,
    onLocalModelSelected: (String?, Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val ext = DarazaTheme.colors
    val inferenceState by inferenceEngine?.state?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf<LocalInferenceState>(LocalInferenceState.Uninitialized) }
    val localReady = inferenceState is LocalInferenceState.Ready
    val modelBusy = inferenceState is LocalInferenceState.Loading || inferenceState is LocalInferenceState.Unloading || inferenceState is LocalInferenceState.Generating
    val recommendation = remember(inferenceEngine) { inferenceEngine?.recommendation() }

    Column(modifier = Modifier.padding(top = Spacing.sm)) {
        Text(stringResource(R.string.ai_local_models_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(
            stringResource(R.string.ai_local_models_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = Spacing.xs),
        )
        Text(stringResource(R.string.ai_chat_provider_title), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        Row(
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(vertical = Spacing.xs),
        ) {
            ChatProviderChoiceButton(
                label = stringResource(R.string.asst_provider_local),
                selected = chatProvider == ChatProvider.LOCAL,
                enabled = true,
                tag = "chat_provider_local",
                modifier = Modifier.weight(1f).fillMaxHeight(),
                onClick = { onChatProviderSelected(ChatProvider.LOCAL) },
            )
            ChatProviderChoiceButton(
                label = stringResource(R.string.asst_provider_gemini),
                selected = chatProvider == ChatProvider.GEMINI,
                enabled = true,
                tag = "chat_provider_gemini",
                modifier = Modifier.weight(1f).fillMaxHeight(),
                onClick = { onChatProviderSelected(ChatProvider.GEMINI) },
            )
        }
        val hintRes = when {
            chatProvider == ChatProvider.LOCAL && localReady -> R.string.ai_chat_provider_local_hint
            chatProvider == ChatProvider.LOCAL -> R.string.ai_chat_provider_local_need_model
            else -> R.string.ai_chat_provider_gemini_hint
        }
        Text(
            stringResource(hintRes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = Spacing.xs),
        )
        recommendation?.let { rec ->
            val summaryText = if (rec.supportsLocalInference && rec.recommendedProfile != null) {
                val rp = rec.recommendedProfile
                if (rec.capability.effectiveRamGb > 0) {
                    stringResource(R.string.ai_local_device_summary_ram, rec.capability.effectiveRamGb, rec.capability.cpuCores, rp.title, rp.tier)
                } else {
                    stringResource(R.string.ai_local_device_summary_generic, rp.title, rp.tier)
                }
            } else {
                stringResource(R.string.ai_local_device_unsupported_summary)
            }
            Text(
                summaryText,
                style = MaterialTheme.typography.bodySmall,
                color = if (rec.supportsLocalInference) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(bottom = Spacing.xs).testTag("local_device_summary"),
            )
        }
        if (inferenceState is LocalInferenceState.Loading) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                modifier = Modifier.padding(bottom = Spacing.xs),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.ai_local_loading), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
        } else if (inferenceState is LocalInferenceState.Failed) {
            val message = (inferenceState as LocalInferenceState.Failed).message
            Text(
                message.ifBlank { stringResource(R.string.ai_local_load_failed) },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(bottom = Spacing.xs),
            )
        }
        DarazaCard(modifier = Modifier.fillMaxWidth(), contentPadding = Spacing.xs) {
            LocalModelProfile.entries.forEachIndexed { index, profile ->
                if (index > 0) HorizontalDivider(color = ext.hairlineBorder)
                val state = states[profile] ?: LocalModelState.NotInstalled
                val modelCap = remember(inferenceEngine, profile) {
                    inferenceEngine?.capability(profile) ?: LocalInferenceCapability(true)
                }
                val isRecommended = recommendation?.recommendedProfile == profile
                Column(modifier = Modifier.fillMaxWidth().padding(Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                    ) {
                        Text(profile.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        if (isRecommended) {
                            StatusBadgePill(
                                text = stringResource(R.string.ai_local_recommended_badge),
                                containerColor = ext.mintTile,
                                contentColor = ext.onMintTile,
                                modifier = Modifier.testTag("local_model_badge_${profile.id}"),
                            )
                        } else if (!modelCap.supported) {
                            StatusBadgePill(
                                text = stringResource(R.string.ai_local_unsupported_badge),
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.testTag("local_model_badge_${profile.id}"),
                            )
                        }
                    }
                    Text(
                        stringResource(R.string.ai_local_model_spec, profile.tier, profile.minRamGb, profile.approximateSize),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!modelCap.supported) {
                        Text(
                            localCapabilityReason(modelCap),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    when (state) {
                        LocalModelState.NotInstalled -> Button(
                            onClick = { scope.launch { manager.download(profile) } },
                            enabled = modelCap.supported,
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget).testTag("local_model_download_${profile.id}"),
                        ) { Text(stringResource(if (modelCap.supported) R.string.ai_local_download else R.string.ai_local_unsupported_badge)) }
                        is LocalModelState.Installed -> Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                            val active = (inferenceState as? LocalInferenceState.Ready)?.model == profile
                            val sizeLabel = formatBytes(state.bytes)
                            Text(
                                stringResource(if (active) R.string.ai_local_active else R.string.ai_local_installed, sizeLabel),
                                color = if (active) MaterialTheme.colorScheme.primary else ext.incomeText,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                            ) {
                                if (active) {
                                    OutlinedButton(
                                        onClick = {
                                            scope.launch {
                                                inferenceEngine?.unload()
                                                onLocalModelSelected(null, true)
                                            }
                                        },
                                        enabled = !modelBusy,
                                        shape = RoundedCornerShape(50),
                                        modifier = Modifier.weight(1f).fillMaxHeight().defaultMinSize(minHeight = Size.minTouchTarget),
                                    ) { Text(stringResource(R.string.ai_local_unload)) }
                                } else if (inferenceEngine != null) {
                                    Button(
                                        onClick = {
                                            manager.installedFile(profile)?.let { file ->
                                                scope.launch {
                                                    if (inferenceEngine.load(profile, file).isSuccess) {
                                                        onLocalModelSelected(profile.id, false)
                                                        onChatProviderSelected(ChatProvider.LOCAL)
                                                    }
                                                }
                                            }
                                        },
                                        enabled = !modelBusy && modelCap.supported,
                                        shape = RoundedCornerShape(50),
                                        modifier = Modifier.weight(1f).fillMaxHeight().defaultMinSize(minHeight = Size.minTouchTarget).testTag("local_model_use_${profile.id}"),
                                    ) { Text(stringResource(R.string.ai_local_use_model)) }
                                }
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            if (active) {
                                                inferenceEngine?.unload()
                                            }
                                            if (active || activeLocalModelId == profile.id) {
                                                onLocalModelSelected(null, true)
                                            }
                                            manager.delete(profile)
                                        }
                                    },
                                    enabled = !modelBusy,
                                    shape = RoundedCornerShape(50),
                                    modifier = Modifier.weight(1f).fillMaxHeight().defaultMinSize(minHeight = Size.minTouchTarget),
                                ) { Text(stringResource(R.string.ai_local_delete)) }
                            }
                        }
                        is LocalModelState.Downloading -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            val label = state.total?.let {
                                stringResource(R.string.ai_local_downloading_pct, (state.received * 100 / it).toInt())
                            } ?: stringResource(R.string.ai_local_downloading)
                            Text(label, modifier = Modifier.weight(1f))
                            OutlinedButton(
                                onClick = manager::cancel,
                                shape = RoundedCornerShape(50),
                                modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget),
                            ) { Text(stringResource(R.string.ai_local_cancel)) }
                        }
                        is LocalModelState.Failed -> Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                            Text(state.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            Button(
                                onClick = { scope.launch { manager.download(profile) } },
                                enabled = modelCap.supported,
                                shape = RoundedCornerShape(50),
                                modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget),
                            ) { Text(stringResource(R.string.ai_local_retry)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun localCapabilityReason(cap: LocalInferenceCapability): String = when (cap.issue) {
    LocalCapabilityIssue.UNSUPPORTED_ABI -> stringResource(R.string.ai_local_issue_abi)
    LocalCapabilityIssue.LOW_RAM_FLAG -> stringResource(R.string.ai_local_issue_low_ram)
    LocalCapabilityIssue.INSUFFICIENT_RAM -> {
        val req = cap.requiredRamGb ?: 3
        val det = cap.detectedRamGb
        if (det != null && det > 0) stringResource(R.string.ai_local_issue_ram, req, det)
        else stringResource(R.string.ai_local_issue_ram_min, req)
    }
    null -> cap.reason.orEmpty()
}

@Composable
private fun ChatProviderChoiceButton(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    tag: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val buttonModifier = modifier.defaultMinSize(minHeight = Size.minTouchTarget).testTag(tag)
    if (selected) {
        Button(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(50), modifier = buttonModifier) {
            Text(label, maxLines = 1)
        }
    } else {
        OutlinedButton(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(50), modifier = buttonModifier) {
            Text(label, maxLines = 1)
        }
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> "%.1f GB".format(bytes / (1024.0 * 1024 * 1024))
    else -> "%.0f MB".format(bytes / (1024.0 * 1024))
}

@Composable
private fun SettingsIconNavRow(
    icon: Painter,
    title: String,
    description: String,
    status: ProviderStatus? = null,
    onClick: () -> Unit,
    tag: String,
) {
    val ext = DarazaTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = Size.minTouchTarget)
            .clickable(onClick = onClick, role = Role.Button)
            .padding(horizontal = Spacing.xs, vertical = Spacing.xs)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        TintedCircleIcon(
            icon = icon,
            containerColor = ext.mintTile,
            contentColor = ext.onMintTile,
            size = 36.dp,
            iconSize = 18.dp,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (status != null) ProviderStatusBadge(status, Modifier.padding(top = Spacing.xxs))
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun SettingsPreview() {
    DarazaTheme(darkTheme = false) {
        SettingsScreen(ThemeMode.SYSTEM, TextSize.STANDARD, AppInfo("0.6.0", 6, "debug"), {}, {})
    }
}
