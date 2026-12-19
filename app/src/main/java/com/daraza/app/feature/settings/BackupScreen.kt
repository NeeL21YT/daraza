package com.daraza.app.feature.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.daraza.app.R
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.common.LocalSnackbar
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.data.backup.BackupService
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.ScreenTopBar
import com.daraza.app.ui.components.SectionHeader
import com.daraza.app.ui.components.StatusBadgePill
import com.daraza.app.ui.components.TintedCircleIcon
import com.daraza.app.ui.theme.DarazaTheme
import kotlinx.coroutines.launch

@Composable
fun BackupRoute(onBack: () -> Unit) {
    val container = LocalAppContainer.current
    val portfolio by remember(container) {
        container.portfolioRepository.observePortfolio(container.todayTicker.today)
    }.collectAsStateWithLifecycle(initialValue = null)
    BackupScreen(
        service = container.backupService,
        borrowerCount = portfolio?.borrowers?.size ?: 0,
        loanCount = portfolio?.loans?.size ?: 0,
        onBack = onBack,
    )
}

@Composable
fun BackupScreen(
    service: BackupService,
    borrowerCount: Int,
    loanCount: Int,
    onBack: () -> Unit,
) {
    val ext = DarazaTheme.colors
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()

    var passphrase by remember { mutableStateOf("") }
    var pendingUri by remember { mutableStateOf<Uri?>(null) }
    var restoring by remember { mutableStateOf(false) }
    var showPassphrase by remember { mutableStateOf(false) }
    var showRestoreWarning by remember { mutableStateOf(false) }

    val createLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) {
            pendingUri = uri
            restoring = false
            showPassphrase = true
        }
    }
    val restoreLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            pendingUri = uri
            showRestoreWarning = true
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        ScreenTopBar(title = stringResource(R.string.settings_backup_row_title), onBack = onBack)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal, vertical = Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.lg),
        ) {
            item(key = "hero") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = ext.mintTile,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(Spacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
                    ) {
                        TintedCircleIcon(
                            icon = painterResource(R.drawable.ic_cloud_backup),
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            size = 56.dp,
                            iconSize = 28.dp,
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                            Text(
                                text = stringResource(R.string.backup_hero_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = ext.onMintTile,
                            )
                            Text(
                                text = stringResource(R.string.backup_hero_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            item(key = "create") {
                Column {
                    SectionHeader(stringResource(R.string.backup_section_create))
                    DarazaCard(modifier = Modifier.fillMaxWidth(), contentPadding = Spacing.sm) {
                        BackupActionRow(
                            icon = painterResource(R.drawable.ic_smartphone),
                            title = stringResource(R.string.backup_device_row_title),
                            subtitle = stringResource(R.string.backup_device_row_body),
                            onClick = { createLauncher.launch("daraza-backup.dzb") },
                        )
                        HorizontalDivider(modifier = Modifier.padding(vertical = Spacing.xs), color = ext.hairlineBorder)
                        Button(
                            onClick = { createLauncher.launch("daraza-backup.dzb") },
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.fillMaxWidth().heightIn(min = Size.fab),
                        ) {
                            Icon(painterResource(R.drawable.ic_cloud_backup), contentDescription = null, modifier = Modifier.size(18.dp))
                            Text(stringResource(R.string.backup_export_action), modifier = Modifier.padding(start = Spacing.xs))
                        }
                    }
                }
            }

            item(key = "restore") {
                Column {
                    SectionHeader(stringResource(R.string.backup_section_restore))
                    DarazaCard(modifier = Modifier.fillMaxWidth(), contentPadding = Spacing.sm) {
                        BackupActionRow(
                            icon = painterResource(R.drawable.ic_receipt),
                            title = stringResource(R.string.backup_file_row_title),
                            subtitle = stringResource(R.string.backup_file_row_body),
                            onClick = { restoreLauncher.launch(arrayOf("application/octet-stream", "application/zip", "*/*")) },
                        )
                        HorizontalDivider(modifier = Modifier.padding(vertical = Spacing.xs), color = ext.hairlineBorder)
                        OutlinedButton(
                            onClick = { restoreLauncher.launch(arrayOf("application/octet-stream", "application/zip", "*/*")) },
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.fillMaxWidth().heightIn(min = Size.minTouchTarget),
                        ) {
                            Text(stringResource(R.string.backup_restore_action))
                        }
                    }
                }
            }

            item(key = "info") {
                Column {
                    SectionHeader(stringResource(R.string.backup_info_title))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        color = ext.mintTile,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                    ) {
                        Column(modifier = Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                            ) {
                                Icon(painterResource(R.drawable.ic_shield_lock), contentDescription = null, tint = ext.onMintTile, modifier = Modifier.size(20.dp))
                                Text(
                                    text = stringResource(R.string.backup_local_note_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f),
                                )
                                StatusBadgePill(
                                    text = "AES-256",
                                    containerColor = MaterialTheme.colorScheme.surface,
                                    contentColor = ext.onMintTile,
                                )
                            }
                            Text(
                                text = stringResource(R.string.backup_info_counts, borrowerCount, loanCount, "AES-256"),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = stringResource(R.string.backup_local_note_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showRestoreWarning) {
        AlertDialog(
            onDismissRequest = { showRestoreWarning = false; pendingUri = null },
            title = { Text(stringResource(R.string.backup_restore_confirm_title)) },
            text = { Text(stringResource(R.string.backup_restore_confirm_body)) },
            confirmButton = {
                Button(onClick = { showRestoreWarning = false; restoring = true; showPassphrase = true }) {
                    Text(stringResource(R.string.action_continue))
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { showRestoreWarning = false; pendingUri = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    if (showPassphrase) {
        val openInputErr = stringResource(R.string.backup_open_input_err)
        val restoreOk = stringResource(R.string.backup_restore_success)
        val openOutputErr = stringResource(R.string.backup_open_output_err)
        val backupOk = stringResource(R.string.backup_create_success)
        AlertDialog(
            onDismissRequest = { showPassphrase = false; pendingUri = null; passphrase = "" },
            title = { Text(stringResource(if (restoring) R.string.backup_restore_decrypt_title else R.string.backup_protect_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Text(stringResource(if (restoring) R.string.backup_decrypt_hint else R.string.backup_protect_hint))
                    OutlinedTextField(
                        value = passphrase,
                        onValueChange = { passphrase = it },
                        label = { Text(stringResource(R.string.backup_passphrase_label)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val uri = pendingUri ?: return@Button
                    val entered = passphrase
                    showPassphrase = false
                    passphrase = ""
                    pendingUri = null
                    scope.launch {
                        val message = if (restoring) {
                            val input = context.contentResolver.openInputStream(uri)
                            if (input == null) {
                                openInputErr
                            } else {
                                when (val result = service.restoreBackup(input, entered)) {
                                    is BackupService.RestoreResult.Success -> restoreOk
                                    is BackupService.RestoreResult.Failure -> result.message
                                }
                            }
                        } else {
                            val output = context.contentResolver.openOutputStream(uri)
                            if (output == null) {
                                openOutputErr
                            } else {
                                when (val result = service.createBackup(output, entered)) {
                                    is BackupService.BackupResult.Success -> backupOk
                                    is BackupService.BackupResult.Failure -> result.message
                                }
                            }
                        }
                        snackbar(message)
                    }
                }) { Text(stringResource(R.string.action_proceed)) }
            },
            dismissButton = {
                OutlinedButton(onClick = { showPassphrase = false; pendingUri = null; passphrase = "" }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

@Composable
private fun BackupActionRow(
    icon: Painter,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    val ext = DarazaTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = Size.minTouchTarget)
            .clickable(onClick = onClick, role = Role.Button)
            .padding(vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        TintedCircleIcon(
            icon = icon,
            containerColor = ext.mintTile,
            contentColor = ext.onMintTile,
            size = 40.dp,
            iconSize = 20.dp,
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

