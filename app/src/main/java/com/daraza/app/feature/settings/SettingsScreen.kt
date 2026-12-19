package com.daraza.app.feature.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.daraza.app.R
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.common.LocalSnackbar
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.core.platform.AppInfo
import com.daraza.app.domain.model.TextSize
import com.daraza.app.domain.model.ThemeMode
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.SectionHeader
import com.daraza.app.ui.components.TextRow
import com.daraza.app.ui.components.ValueRow
import com.daraza.app.ui.theme.DarazaTheme
import kotlinx.coroutines.launch

@Composable
fun SettingsRoute(onOpenGemini: () -> Unit = {}, onOpenSarvam: () -> Unit = {}, onOpenVoice: () -> Unit = {}, onOpenPin: () -> Unit = {}) {
    val container = LocalAppContainer.current
    val viewModel: SettingsViewModel = viewModel(
        factory = SettingsViewModel.factory(container.settingsRepository, container.ai),
    )
    val aiStatuses by viewModel.aiStatuses.collectAsStateWithLifecycle()
    val pinSet by viewModel.pinSet.collectAsStateWithLifecycle()
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val textSize by viewModel.textSize.collectAsStateWithLifecycle()
    val appInfo = remember { AppInfo.current() }
    SettingsScreen(
        themeMode = themeMode,
        textSize = textSize,
        appInfo = appInfo,
        onThemeSelected = viewModel::onThemeSelected,
        onTextSizeSelected = viewModel::onTextSizeSelected,
        aiStatuses = aiStatuses,
        pinSet = pinSet,
        onOpenGemini = onOpenGemini, onOpenSarvam = onOpenSarvam, onOpenVoice = onOpenVoice, onOpenPin = onOpenPin,
        backupService = container.backupService,
    )
}

@Composable
fun SettingsScreen(
    themeMode: ThemeMode,
    textSize: TextSize,
    appInfo: AppInfo,
    onThemeSelected: (ThemeMode) -> Unit,
    onTextSizeSelected: (TextSize) -> Unit,
    aiStatuses: Map<com.daraza.app.ai.provider.ProviderId, com.daraza.app.ai.provider.ProviderStatus> = emptyMap(),
    pinSet: Boolean = false,
    onOpenGemini: () -> Unit = {},
    onOpenSarvam: () -> Unit = {},
    onOpenVoice: () -> Unit = {},
    onOpenPin: () -> Unit = {},
    backupService: com.daraza.app.data.backup.BackupService? = null,
) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal, vertical = Spacing.md),
        verticalArrangement = Arrangement.spacedBy(Spacing.lg),
    ) {
        item(key = "title") {
            Text(
                text = stringResource(R.string.settings_title),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.semantics { heading() },
            )
        }

        item(key = "appearance") {
            Column {
                SectionHeader(stringResource(R.string.settings_appearance))
                DarazaCard(modifier = Modifier.fillMaxWidth(), contentPadding = Spacing.xs) {
                    Column(modifier = Modifier.selectableGroup()) {
                        ChoiceRow(ThemeMode.SYSTEM, R.string.theme_system, R.string.theme_system_desc, themeMode, onThemeSelected)
                        ChoiceRow(ThemeMode.LIGHT, R.string.theme_light, R.string.theme_light_desc, themeMode, onThemeSelected)
                        ChoiceRow(ThemeMode.DARK, R.string.theme_dark, R.string.theme_dark_desc, themeMode, onThemeSelected)
                    }
                }
            }
        }

        item(key = "text_size") {
            Column {
                SectionHeader(stringResource(R.string.settings_text_size))
                DarazaCard(modifier = Modifier.fillMaxWidth(), contentPadding = Spacing.xs) {
                    Column(modifier = Modifier.selectableGroup()) {
                        ChoiceRow(TextSize.STANDARD, R.string.text_size_standard, R.string.text_size_standard_desc, textSize, onTextSizeSelected)
                        ChoiceRow(TextSize.LARGE, R.string.text_size_large, R.string.text_size_large_desc, textSize, onTextSizeSelected)
                        ChoiceRow(TextSize.EXTRA_LARGE, R.string.text_size_extra_large, R.string.text_size_extra_large_desc, textSize, onTextSizeSelected)
                    }
                }
            }
        }

        item(key = "preferences") {
            Column {
                SectionHeader(stringResource(R.string.settings_preferences))
                DarazaCard(modifier = Modifier.fillMaxWidth()) {
                    ValueRow(stringResource(R.string.pref_currency), stringResource(R.string.pref_currency_value))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ValueRow(stringResource(R.string.pref_language), stringResource(R.string.pref_language_value))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ValueRow(stringResource(R.string.pref_regional), stringResource(R.string.pref_regional_value))
                }
            }
        }

        item(key = "ai") {
            Column {
                SectionHeader(stringResource(R.string.settings_ai))
                DarazaCard(modifier = Modifier.fillMaxWidth(), contentPadding = Spacing.xs) {
                    AiRow(stringResource(R.string.ai_gemini_name), stringResource(R.string.ai_gemini_row_desc), aiStatuses[com.daraza.app.ai.provider.ProviderId.GEMINI], onOpenGemini, "settings_gemini")
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    AiRow(stringResource(R.string.ai_sarvam_name), stringResource(R.string.ai_sarvam_row_desc), aiStatuses[com.daraza.app.ai.provider.ProviderId.SARVAM], onOpenSarvam, "settings_sarvam")
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    AiRow(stringResource(R.string.ai_voice_title), stringResource(R.string.ai_voice_row_desc), null, onOpenVoice, "settings_voice")
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    AiRow(stringResource(R.string.ai_pin_screen_title), stringResource(if (pinSet) R.string.ai_pin_row_set else R.string.ai_pin_row_unset), null, onOpenPin, "settings_pin")
                }
            }
        }

        item(key = "privacy") {
            Column {
                SectionHeader(stringResource(R.string.settings_privacy))
                DarazaCard(modifier = Modifier.fillMaxWidth()) {
                    TextRow(stringResource(R.string.privacy_local_title), stringResource(R.string.privacy_local_body))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    TextRow(stringResource(R.string.privacy_offline_title), stringResource(R.string.privacy_offline_body))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    TextRow(stringResource(R.string.privacy_no_account_title), stringResource(R.string.privacy_no_account_body))
                }
            }
        }

        if (backupService != null) {
            item(key = "backup_recovery") { BackupRecoveryCard(backupService) }
        }

        item(key = "about") {
            Column {
                SectionHeader(stringResource(R.string.settings_about))
                DarazaCard(modifier = Modifier.fillMaxWidth()) {
                    ValueRow(stringResource(R.string.about_application), stringResource(R.string.app_name))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ValueRow(
                        stringResource(R.string.about_version),
                        stringResource(R.string.about_version_value, appInfo.versionName, appInfo.versionCode),
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ValueRow(
                        stringResource(R.string.about_build),
                        stringResource(R.string.about_build_value, appInfo.buildType.replaceFirstChar { it.uppercase() }),
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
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

@Composable
private fun BackupRecoveryCard(service: com.daraza.app.data.backup.BackupService) {
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    var passphrase by remember { mutableStateOf("") }
    var pendingUri by remember { mutableStateOf<Uri?>(null) }
    var restoring by remember { mutableStateOf(false) }
    var showPassphrase by remember { mutableStateOf(false) }
    var showRestoreWarning by remember { mutableStateOf(false) }
    val createLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) { pendingUri = uri; restoring = false; showPassphrase = true }
    }
    val restoreLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { pendingUri = uri; showRestoreWarning = true }
    }

    Column {
        SectionHeader("Backup & Recovery")
        DarazaCard(modifier = Modifier.fillMaxWidth()) {
            TextRow("Create encrypted backup", "Export all local Daraza data through Android storage.")
            Button(onClick = { createLauncher.launch("daraza-backup.dzb") }, modifier = Modifier.padding(horizontal = Spacing.sm)) { Text("Create backup") }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            TextRow("Restore backup", "Validate the backup, then replace active local data only after confirmation.")
            Button(onClick = { restoreLauncher.launch(arrayOf("application/octet-stream", "application/zip", "*/*")) }, modifier = Modifier.padding(horizontal = Spacing.sm)) { Text("Choose backup") }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            TextRow("Local-only protection", "A backup saved only on this device does not protect against device loss. Automatic backups and device synchronization are not enabled yet.")
        }
    }

    if (showRestoreWarning) {
        AlertDialog(
            onDismissRequest = { showRestoreWarning = false; pendingUri = null },
            title = { Text("Replace local data?") },
            text = { Text("Restoring replaces the active local database with the validated backup. This cannot be undone. Continue only if this is the backup you intend to use.") },
            confirmButton = { Button(onClick = { showRestoreWarning = false; restoring = true; showPassphrase = true }) { Text("Continue") } },
            dismissButton = { Button(onClick = { showRestoreWarning = false; pendingUri = null }) { Text("Cancel") } },
        )
    }
    if (showPassphrase) {
        AlertDialog(
            onDismissRequest = { showPassphrase = false; pendingUri = null },
            title = { Text(if (restoring) "Decrypt backup" else "Protect backup") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Text(if (restoring) "Enter the passphrase used when this backup was created." else "Use at least 8 characters. This passphrase is required after reinstall.")
                    OutlinedTextField(value = passphrase, onValueChange = { passphrase = it }, label = { Text("Passphrase") }, singleLine = true)
                }
            },
            confirmButton = {
                Button(onClick = {
                    val uri = pendingUri ?: return@Button
                    showPassphrase = false
                    scope.launch {
                        val message = if (restoring) {
                            val input = context.contentResolver.openInputStream(uri)
                            if (input == null) "Unable to open the selected backup" else service.restoreBackup(input, passphrase).let { result ->
                                if (result is com.daraza.app.data.backup.BackupService.RestoreResult.Success) "Backup restored successfully" else (result as com.daraza.app.data.backup.BackupService.RestoreResult.Failure).message
                            }
                        } else {
                            val output = context.contentResolver.openOutputStream(uri)
                            if (output == null) "Unable to open the selected destination" else service.createBackup(output, passphrase).let { result ->
                                if (result is com.daraza.app.data.backup.BackupService.BackupResult.Success) "Encrypted backup created successfully" else (result as com.daraza.app.data.backup.BackupService.BackupResult.Failure).message
                            }
                        }
                        snackbar(message)
                        passphrase = ""
                        pendingUri = null
                    }
                }) { Text("Proceed") }
            },
            dismissButton = { Button(onClick = { showPassphrase = false; pendingUri = null }) { Text("Cancel") } },
        )
    }
}

/** A tappable row that opens an AI or voice settings screen, with a status in words. */
@Composable
private fun AiRow(title: String, description: String, status: com.daraza.app.ai.provider.ProviderStatus?, onClick: () -> Unit, tag: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = Size.minTouchTarget)
            .clickable(onClick = onClick, role = Role.Button)
            .padding(horizontal = Spacing.sm, vertical = Spacing.xs)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (status != null) com.daraza.app.feature.ai.ProviderStatusBadge(status, Modifier.padding(top = Spacing.xxs))
        }
        Text("›", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** One radio choice. The whole row is the click target (large and easy to hit). */
@Composable
private fun <T> ChoiceRow(
    option: T,
    titleRes: Int,
    descriptionRes: Int,
    selected: T,
    onSelected: (T) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = Size.minTouchTarget)
            .selectable(
                selected = option == selected,
                onClick = { onSelected(option) },
                role = Role.RadioButton,
            )
            .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        // The whole row is the click target; the button itself only reflects state.
        RadioButton(selected = option == selected, onClick = null)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(titleRes),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(descriptionRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun SettingsPreview() {
    DarazaTheme(darkTheme = false) {
        SettingsScreen(ThemeMode.SYSTEM, TextSize.STANDARD, AppInfo("0.1.0", 1, "debug"), {}, {})
    }
}
