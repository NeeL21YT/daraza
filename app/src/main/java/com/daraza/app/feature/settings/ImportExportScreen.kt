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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import com.daraza.app.R
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.common.LocalSnackbar
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.data.backup.LedgerSpreadsheetService
import com.daraza.app.data.backup.SpreadsheetExportResult
import com.daraza.app.data.backup.SpreadsheetImportResult
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.HintCard
import com.daraza.app.ui.components.ScreenTopBar
import com.daraza.app.ui.components.SectionHeader
import com.daraza.app.ui.components.TintedCircleIcon
import com.daraza.app.ui.theme.DarazaTheme
import kotlinx.coroutines.launch

@Composable
fun ImportExportRoute(onBack: () -> Unit) {
    val container = LocalAppContainer.current
    val service = remember(container) {
        LedgerSpreadsheetService(
            portfolio = container.portfolioRepository,
            borrowers = container.borrowerRepository,
            loans = container.loanRepository,
            repayments = container.repaymentRepository,
            clock = container.clock,
        )
    }
    ImportExportScreen(service = service, onBack = onBack)
}

@Composable
fun ImportExportScreen(service: LedgerSpreadsheetService, onBack: () -> Unit) {
    val ext = DarazaTheme.colors
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()

    var busy by remember { mutableStateOf(false) }
    var lastStatus by remember { mutableStateOf<String?>(null) }

    val openOutputErr = stringResource(R.string.backup_open_output_err)
    val openInputErr = stringResource(R.string.backup_open_input_err)
    val exportOkFmt = stringResource(R.string.ie_export_success)
    val exportFailFmt = stringResource(R.string.ie_export_failed)
    val importOkFmt = stringResource(R.string.ie_import_success)
    val importFailFmt = stringResource(R.string.ie_import_failed)

    fun handleExport(uri: Uri?, asXlsx: Boolean) {
        if (uri == null || busy) return
        busy = true
        scope.launch {
            val out = context.contentResolver.openOutputStream(uri)
            val msg = if (out == null) {
                openOutputErr
            } else {
                when (val res = if (asXlsx) service.exportXlsx(out) else service.exportCsv(out)) {
                    is SpreadsheetExportResult.Success -> String.format(exportOkFmt, res.borrowers, res.loans, res.repayments)
                    is SpreadsheetExportResult.Failure -> String.format(exportFailFmt, res.message)
                }
            }
            busy = false
            lastStatus = msg
            snackbar(msg)
        }
    }

    fun handleImport(uri: Uri?, asXlsx: Boolean) {
        if (uri == null || busy) return
        busy = true
        scope.launch {
            val input = context.contentResolver.openInputStream(uri)
            val msg = if (input == null) {
                openInputErr
            } else {
                when (val res = if (asXlsx) service.importXlsx(input) else service.importCsv(input)) {
                    is SpreadsheetImportResult.Success -> String.format(
                        importOkFmt,
                        res.borrowersImported,
                        res.loansImported,
                        res.repaymentsImported,
                        res.skippedRows,
                    )
                    is SpreadsheetImportResult.Failure -> String.format(importFailFmt, res.message)
                }
            }
            busy = false
            lastStatus = msg
            snackbar(msg)
        }
    }

    val createXlsx = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
    ) { handleExport(it, asXlsx = true) }
    val createCsv = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv"),
    ) { handleExport(it, asXlsx = false) }
    val openXlsx = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { handleImport(it, asXlsx = true) }
    val openCsv = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { handleImport(it, asXlsx = false) }

    Column(modifier = Modifier.fillMaxSize()) {
        ScreenTopBar(title = stringResource(R.string.settings_import_export_title), onBack = onBack)
        if (busy) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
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
                            icon = painterResource(R.drawable.ic_receipt),
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            size = 52.dp,
                            iconSize = 24.dp,
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                            Text(stringResource(R.string.ie_hero_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = ext.onMintTile)
                            Text(stringResource(R.string.ie_hero_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            lastStatus?.let { statusText ->
                item(key = "status") {
                    HintCard(statusText)
                }
            }

            item(key = "export") {
                Column {
                    SectionHeader(stringResource(R.string.ie_section_export))
                    DarazaCard(modifier = Modifier.fillMaxWidth(), contentPadding = Spacing.xs) {
                        SpreadsheetActionRow(
                            icon = painterResource(R.drawable.ic_download),
                            title = stringResource(R.string.ie_export_xlsx_title),
                            subtitle = stringResource(R.string.ie_export_xlsx_body),
                            enabled = !busy,
                            onClick = { createXlsx.launch("daraza-ledger.xlsx") },
                        )
                        HorizontalDivider(color = ext.hairlineBorder)
                        SpreadsheetActionRow(
                            icon = painterResource(R.drawable.ic_download),
                            title = stringResource(R.string.ie_export_csv_title),
                            subtitle = stringResource(R.string.ie_export_csv_body),
                            enabled = !busy,
                            onClick = { createCsv.launch("daraza-ledger.csv") },
                        )
                    }
                }
            }

            item(key = "import") {
                Column {
                    SectionHeader(stringResource(R.string.ie_section_import))
                    DarazaCard(modifier = Modifier.fillMaxWidth(), contentPadding = Spacing.xs) {
                        SpreadsheetActionRow(
                            icon = painterResource(R.drawable.ic_receipt),
                            title = stringResource(R.string.ie_import_xlsx_title),
                            subtitle = stringResource(R.string.ie_import_xlsx_body),
                            enabled = !busy,
                            onClick = {
                                openXlsx.launch(arrayOf("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/octet-stream", "*/*"))
                            },
                        )
                        HorizontalDivider(color = ext.hairlineBorder)
                        SpreadsheetActionRow(
                            icon = painterResource(R.drawable.ic_receipt),
                            title = stringResource(R.string.ie_import_csv_title),
                            subtitle = stringResource(R.string.ie_import_csv_body),
                            enabled = !busy,
                            onClick = {
                                openCsv.launch(arrayOf("text/csv", "text/comma-separated-values", "application/csv", "*/*"))
                            },
                        )
                    }
                }
            }

            item(key = "safety") {
                HintCard(stringResource(R.string.ie_safety_note))
            }
        }
    }
}

@Composable
private fun SpreadsheetActionRow(
    icon: Painter,
    title: String,
    subtitle: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val ext = DarazaTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = Size.minTouchTarget)
            .clickable(enabled = enabled, onClick = onClick, role = Role.Button)
            .padding(horizontal = Spacing.xs, vertical = Spacing.xs),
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

