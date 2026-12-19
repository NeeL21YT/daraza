package com.daraza.app.feature.ai

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.daraza.app.R
import com.daraza.app.ai.provider.GeminiModels
import com.daraza.app.ai.provider.ProviderId
import com.daraza.app.ai.security.SecureClipboard
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.common.LocalSnackbar
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.ui.components.ConfirmDialog
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.ScreenTopBar
import com.daraza.app.ui.components.SectionHeader
import com.daraza.app.ui.components.TextRow
import com.daraza.app.util.DateFormatter
import java.time.Instant

@Composable
fun ProviderSettingsRoute(provider: ProviderId, onBack: () -> Unit, onSetUpPin: () -> Unit) {
    val ai = LocalAppContainer.current.ai
    val vm: ProviderSettingsViewModel = viewModel(key = "provider-${provider.name}", factory = ProviderSettingsViewModel.factory(provider, ai))
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current

    // Leaving the screen or the app always hides a revealed key.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.onScreenStopped() }
    LaunchedEffect(vm) {
        vm.effectFlow.collect { e -> if (e is ProviderEffect.CopyKey) SecureClipboard.copy(context, provider.displayName, e.key) }
    }

    // The system prompt (fingerprint / other biometrics / screen lock) is launched whenever the VM asks for it.
    val auth = state.auth
    val promptTitle = stringResource(R.string.ai_auth_title)
    val promptSubtitle = stringResource(R.string.ai_auth_subtitle)
    val usePin = stringResource(R.string.ai_auth_use_pin)
    LaunchedEffect(auth) {
        if (auth is AuthState.Device) {
            val activity = context.findFragmentActivity()
            val outcome = if (activity == null) com.daraza.app.ai.security.BiometricOutcome.Unavailable
            else ai.deviceAuth.authenticate(activity, promptTitle, promptSubtitle, if (state.pinSet) usePin else null)
            vm.onDeviceAuthResult(outcome)
        }
    }

    val message = state.message?.text()
    LaunchedEffect(message) { if (message != null) { snackbar(message); vm.consumeMessage() } }

    ProviderSettingsScreen(provider, state, vm, onBack, onSetUpPin, context)
}

@Composable
private fun ProviderMessage.text(): String = when (this) {
    ProviderMessage.KeySaved -> stringResource(R.string.ai_msg_saved)
    is ProviderMessage.KeyRejected -> problem.message()
    ProviderMessage.StorageFailed -> stringResource(R.string.ai_msg_storage_failed)
    ProviderMessage.KeyDeleted -> stringResource(R.string.ai_msg_deleted)
    ProviderMessage.Copied -> stringResource(R.string.ai_msg_copied)
    ProviderMessage.TestPassed -> stringResource(R.string.ai_msg_test_passed)
    is ProviderMessage.TestFailed -> error.message()
    ProviderMessage.ModelSaved -> stringResource(R.string.ai_msg_model_saved)
    ProviderMessage.ModelInvalid -> stringResource(R.string.ai_msg_model_invalid)
    ProviderMessage.KeyUnrecoverable -> stringResource(R.string.ai_err_key_unrecoverable)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProviderSettingsScreen(
    provider: ProviderId,
    state: ProviderUiState,
    vm: ProviderSettingsViewModel,
    onBack: () -> Unit,
    onSetUpPin: () -> Unit,
    context: Context,
) {
    var editing by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    // After authenticating for REPLACE / DELETE the matching dialog opens once.
    LaunchedEffect(state.unlocked) {
        when (state.unlocked) {
            SensitiveAction.REPLACE -> { editing = true; vm.dismissUnlocked() }
            SensitiveAction.DELETE -> { confirmDelete = true; vm.dismissUnlocked() }
            else -> Unit
        }
    }

    Column(Modifier.fillMaxSize()) {
        ScreenTopBar(provider.displayName, onBack)
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal, vertical = Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.lg),
        ) {
            item(key = "role") {
                Text(
                    stringResource(if (provider == ProviderId.GEMINI) R.string.ai_gemini_role else R.string.ai_sarvam_role),
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item(key = "status") {
                Column {
                    SectionHeader(stringResource(R.string.ai_section_status))
                    DarazaCard(Modifier.fillMaxWidth()) {
                        ProviderStatusBadge(state.status)
                        Text(
                            stringResource(statusHelp(state.status)),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = Spacing.xs),
                        )
                        state.testedAtMillis?.let {
                            Text(stringResource(R.string.ai_last_tested, DateFormatter.format(Instant.ofEpochMilli(it))), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.xxs))
                        }
                        OutlinedButton(
                            onClick = vm::testConnection, enabled = state.hasKey && !state.testing && state.status != com.daraza.app.ai.provider.ProviderStatus.KEY_UNRECOVERABLE,
                            modifier = Modifier.padding(top = Spacing.sm).defaultMinSize(minHeight = Size.minTouchTarget),
                        ) {
                            if (state.testing) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Text(stringResource(R.string.ai_testing), Modifier.padding(start = Spacing.xs)) }
                            else Text(stringResource(R.string.ai_test_connection))
                        }
                        if (provider == ProviderId.SARVAM) Text(stringResource(R.string.ai_sarvam_test_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.xs))
                    }
                }
            }
            item(key = "key") {
                Column {
                    SectionHeader(stringResource(R.string.ai_section_key))
                    DarazaCard(Modifier.fillMaxWidth()) {
                        if (!state.hasKey) {
                            Text(stringResource(R.string.ai_no_key_body), style = MaterialTheme.typography.bodyMedium)
                            Button(onClick = { editing = true }, modifier = Modifier.padding(top = Spacing.sm).defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.ai_add_key)) }
                        } else {
                            val revealed = state.revealedKey
                            KeyLine(
                                text = revealed ?: state.masked ?: stringResource(R.string.ai_key_unreadable),
                                spokenDescription = if (revealed != null) stringResource(R.string.ai_key_shown_cd) else stringResource(R.string.ai_key_hidden_cd),
                            )
                            if (state.status == com.daraza.app.ai.provider.ProviderStatus.KEY_UNRECOVERABLE) {
                                Text(stringResource(R.string.ai_err_key_unrecoverable), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = Spacing.xs))
                            } else if (revealed != null) {
                                Text(stringResource(R.string.ai_key_auto_hide), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.xs))
                            }
                            FlowRow(Modifier.padding(top = Spacing.sm), horizontalArrangement = Arrangement.spacedBy(Spacing.xs), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                                val unreadable = state.status == com.daraza.app.ai.provider.ProviderStatus.KEY_UNRECOVERABLE
                                if (revealed != null) OutlinedButton(onClick = vm::hide, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.ai_hide_key)) }
                                else OutlinedButton(onClick = { vm.request(SensitiveAction.REVEAL) }, enabled = !unreadable, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.ai_reveal_key)) }
                                OutlinedButton(onClick = { vm.request(SensitiveAction.COPY) }, enabled = !unreadable, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.ai_copy_key)) }
                                OutlinedButton(onClick = { vm.request(SensitiveAction.REPLACE) }, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.ai_replace_key)) }
                                OutlinedButton(onClick = { vm.request(SensitiveAction.DELETE) }, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.ai_delete_key), color = MaterialTheme.colorScheme.error) }
                            }
                        }
                    }
                }
            }
            if (provider == ProviderId.GEMINI) item(key = "model") { ModelCard(state.model, state.fallbackEnabled, vm::setModel, vm::setFallbackEnabled) }
            if (provider == ProviderId.SARVAM) item(key = "voice") {
                Column {
                    SectionHeader(stringResource(R.string.ai_section_voice_models))
                    DarazaCard(Modifier.fillMaxWidth()) {
                        TextRow(stringResource(R.string.ai_stt_title), stringResource(R.string.ai_stt_body))
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        TextRow(stringResource(R.string.ai_tts_title), stringResource(R.string.ai_tts_body))
                    }
                }
            }
            item(key = "privacy") {
                Column {
                    SectionHeader(stringResource(R.string.ai_section_privacy))
                    DarazaCard(Modifier.fillMaxWidth()) {
                        Text(stringResource(if (provider == ProviderId.GEMINI) R.string.ai_gemini_privacy else R.string.ai_sarvam_privacy), style = MaterialTheme.typography.bodyMedium)
                        Text(stringResource(R.string.ai_byok_limit), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.xs))
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- dialogs
    when (val a = state.auth) {
        is AuthState.Pin -> PinEntryDialog(
            title = stringResource(R.string.ai_pin_title), message = stringResource(R.string.ai_pin_prompt),
            attemptsLeft = a.attemptsLeft, lockedSeconds = a.lockedSeconds, onSubmit = vm::submitPin, onDismiss = vm::dismissAuth,
        )
        AuthState.NoMethod -> AlertDialog(
            onDismissRequest = vm::dismissAuth,
            title = { Text(stringResource(R.string.ai_nomethod_title)) },
            text = { Text(stringResource(R.string.ai_nomethod_body)) },
            confirmButton = { TextButton(onClick = { vm.dismissAuth(); onSetUpPin() }) { Text(stringResource(R.string.ai_pin_set_up)) } },
            dismissButton = { TextButton(onClick = vm::dismissAuth) { Text(stringResource(R.string.action_cancel)) } },
        )
        else -> Unit
    }
    if (editing) KeyEditorDialog(provider, replacing = state.hasKey, saving = state.saving, onSave = { vm.saveKey(it); editing = false }, onDismiss = { editing = false })
    if (confirmDelete) ConfirmDialog(
        title = stringResource(R.string.ai_delete_title), confirmLabel = stringResource(R.string.ai_delete_confirm),
        onConfirm = { confirmDelete = false; vm.deleteKey() }, onDismiss = { confirmDelete = false },
    ) { Text(stringResource(R.string.ai_delete_body, provider.displayName)) }
}

private fun statusHelp(s: com.daraza.app.ai.provider.ProviderStatus): Int = when (s) {
    com.daraza.app.ai.provider.ProviderStatus.NOT_CONFIGURED -> R.string.ai_help_not_configured
    com.daraza.app.ai.provider.ProviderStatus.CONFIGURED -> R.string.ai_help_configured
    com.daraza.app.ai.provider.ProviderStatus.CONNECTED -> R.string.ai_help_connected
    com.daraza.app.ai.provider.ProviderStatus.CONNECTION_FAILED -> R.string.ai_help_failed
    com.daraza.app.ai.provider.ProviderStatus.INVALID_KEY -> R.string.ai_help_invalid
    com.daraza.app.ai.provider.ProviderStatus.TEMPORARILY_UNAVAILABLE -> R.string.ai_help_unavailable
    com.daraza.app.ai.provider.ProviderStatus.KEY_UNRECOVERABLE -> R.string.ai_help_unrecoverable
}

@Composable
private fun KeyEditorDialog(provider: ProviderId, replacing: Boolean, saving: Boolean, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (replacing) R.string.ai_replace_title else R.string.ai_add_title, provider.displayName)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(stringResource(R.string.ai_key_dialog_body), style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = text, onValueChange = { text = it }, singleLine = true,
                    label = { Text(stringResource(R.string.ai_key_label)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(stringResource(R.string.ai_key_dialog_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(text) }, enabled = text.isNotBlank() && !saving) { Text(stringResource(R.string.action_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun ModelCard(current: String, fallbackEnabled: Boolean, onSave: (String) -> Unit, onToggleFallback: (Boolean) -> Unit) {
    var custom by remember(current) { mutableStateOf(if (current in GeminiModels.presets) "" else current) }
    val fallbackOrder = remember(current) { GeminiModels.fallbackModelsFor(current).joinToString(" → ") }
    Column {
        SectionHeader(stringResource(R.string.ai_section_model))
        DarazaCard(Modifier.fillMaxWidth(), contentPadding = Spacing.xs) {
            Column(Modifier.selectableGroup()) {
                GeminiModels.presets.forEach { id ->
                    Row(
                        Modifier.fillMaxWidth().defaultMinSize(minHeight = Size.minTouchTarget).selectable(selected = id == current, onClick = { onSave(id) }, role = Role.RadioButton).padding(horizontal = Spacing.sm, vertical = Spacing.xs),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    ) {
                        RadioButton(selected = id == current, onClick = null)
                        Column {
                            Text(id, style = MaterialTheme.typography.bodyLarge)
                            Text(stringResource(modelNote(id)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(Modifier.padding(Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                OutlinedTextField(
                    value = custom, onValueChange = { custom = it.trim().lowercase().take(64) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.ai_model_custom)) }, supportingText = { Text(stringResource(R.string.ai_model_custom_hint)) },
                )
                OutlinedButton(onClick = { onSave(custom) }, enabled = custom.isNotBlank() && custom != current, modifier = Modifier.defaultMinSize(minHeight = Size.minTouchTarget)) { Text(stringResource(R.string.ai_model_use)) }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                Modifier.fillMaxWidth().defaultMinSize(minHeight = Size.minTouchTarget)
                    .toggleable(value = fallbackEnabled, onValueChange = onToggleFallback, role = Role.Switch)
                    .padding(horizontal = Spacing.sm, vertical = Spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.ai_model_fallback_title), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        if (fallbackEnabled) stringResource(R.string.ai_model_fallback_desc_on, fallbackOrder) else stringResource(R.string.ai_model_fallback_desc_off),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = fallbackEnabled, onCheckedChange = null)
            }
        }
    }
}

private fun modelNote(id: String): Int = when (id) {
    "gemini-3.8-flash" -> R.string.ai_model_note_default
    "gemini-3.6-flash" -> R.string.ai_model_note_previous
    else -> R.string.ai_model_note_lite
}
