package com.daraza.app.feature.borrower

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.daraza.app.R
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.common.LocalSnackbar
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.domain.model.BorrowerSummary
import com.daraza.app.domain.model.LoanSummary
import com.daraza.app.feature.common.LoanRow
import com.daraza.app.ui.components.AmountText
import com.daraza.app.ui.components.ConfirmDialog
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.LoadingView
import com.daraza.app.ui.components.MessageView
import com.daraza.app.ui.components.ScreenTopBar
import com.daraza.app.ui.components.SectionHeader
import com.daraza.app.ui.components.StatusChip
import com.daraza.app.ui.components.TextRow
import com.daraza.app.ui.components.ValueRow
import com.daraza.app.ui.theme.AmountTextStyle
import com.daraza.app.util.DateFormatter

@Composable
fun BorrowerDetailsRoute(
    borrowerId: String,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onAddLoan: () -> Unit,
    onOpenLoan: (String) -> Unit,
) {
    val container = LocalAppContainer.current
    val viewModel: BorrowerDetailsViewModel = viewModel(
        factory = BorrowerDetailsViewModel.factory(container.portfolioRepository, container.borrowerRepository, borrowerId, container.todayTicker.today),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    LaunchedEffect(state.error) { state.error?.let { snackbar(it); viewModel.onEvent(BorrowerDetailsEvent.ErrorShown) } }
    BorrowerDetailsScreen(state, viewModel::onEvent, onBack, onEdit, onAddLoan, onOpenLoan)
}

@Composable
fun BorrowerDetailsScreen(
    state: BorrowerDetailsUiState,
    onEvent: (BorrowerDetailsEvent) -> Unit,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onAddLoan: () -> Unit,
    onOpenLoan: (String) -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        ScreenTopBar(title = state.summary?.borrower?.name ?: stringResource(R.string.borrower_title), onBack = onBack)
        val summary = state.summary
        when {
            state.isLoading -> LoadingView()
            summary == null -> MessageView(stringResource(R.string.borrower_not_found_title), stringResource(R.string.borrower_not_found_body))
            else -> Content(summary, state, onEvent, onEdit, onAddLoan, onOpenLoan)
        }
    }
    if (state.showArchiveConfirm) {
        ConfirmDialog(
            title = stringResource(R.string.archive_confirm_title),
            confirmLabel = stringResource(R.string.action_archive),
            onConfirm = { onEvent(BorrowerDetailsEvent.ArchiveConfirmed) },
            onDismiss = { onEvent(BorrowerDetailsEvent.ArchiveDismissed) },
            isBusy = state.isWorking,
        ) { Text(stringResource(R.string.archive_confirm_body), style = MaterialTheme.typography.bodyLarge) }
    }
}

@Composable
private fun Content(
    summary: BorrowerSummary,
    state: BorrowerDetailsUiState,
    onEvent: (BorrowerDetailsEvent) -> Unit,
    onEdit: () -> Unit,
    onAddLoan: () -> Unit,
    onOpenLoan: (String) -> Unit,
) {
    val borrower = summary.borrower
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal, vertical = Spacing.sm),
        verticalArrangement = Arrangement.spacedBy(Spacing.lg),
    ) {
        item(key = "status") { BorrowerStatusChip(summary.status()) }

        item(key = "money") {
            DarazaCard(modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.label_total_outstanding), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                AmountText(summary.totalOutstanding, style = AmountTextStyle.Hero)
                HorizontalDivider(modifier = Modifier.padding(vertical = Spacing.sm), color = MaterialTheme.colorScheme.outlineVariant)
                MoneyLine(stringResource(R.string.label_total_lent), summary.totalLent)
                MoneyLine(stringResource(R.string.label_repayments_received), summary.totalRepaid)
                ValueRow(
                    stringResource(R.string.label_active_loans),
                    pluralStringResource(R.plurals.loans_count, summary.openLoanCount, summary.openLoanCount),
                )
                ValueRow(
                    stringResource(R.string.label_settled_loans),
                    pluralStringResource(R.plurals.loans_count, summary.settledLoanCount, summary.settledLoanCount),
                )
            }
        }

        item(key = "actions") {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                if (!borrower.isArchived) {
                    Button(onClick = onAddLoan, modifier = Modifier.fillMaxWidth().heightIn(min = Size.fab)) {
                        Text(stringResource(R.string.action_add_loan), style = MaterialTheme.typography.titleMedium)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    OutlinedButton(onClick = onEdit, modifier = Modifier.weight(1f).heightIn(min = Size.minTouchTarget)) {
                        Text(stringResource(R.string.action_edit))
                    }
                    if (borrower.isArchived) {
                        OutlinedButton(
                            onClick = { onEvent(BorrowerDetailsEvent.RestoreClicked) }, enabled = !state.isWorking,
                            modifier = Modifier.weight(1f).heightIn(min = Size.minTouchTarget),
                        ) { Text(stringResource(R.string.action_restore)) }
                    } else {
                        OutlinedButton(
                            onClick = { onEvent(BorrowerDetailsEvent.ArchiveClicked) },
                            modifier = Modifier.weight(1f).heightIn(min = Size.minTouchTarget),
                        ) { Text(stringResource(R.string.action_archive)) }
                    }
                }
            }
        }

        item(key = "contact") {
            Column {
                SectionHeader(stringResource(R.string.section_contact))
                DarazaCard(modifier = Modifier.fillMaxWidth()) {
                    val rows = listOfNotNull(
                        borrower.phoneNumber?.let { R.string.field_phone to it },
                        borrower.email?.let { R.string.field_email to it },
                        borrower.address?.let { R.string.field_address to it },
                        borrower.notes?.let { R.string.field_notes to it },
                    )
                    if (rows.isEmpty()) {
                        Text(stringResource(R.string.contact_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        rows.forEachIndexed { i, (label, value) ->
                            if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            TextRow(stringResource(label), value)
                        }
                    }
                }
            }
        }

        item(key = "loans-header") { SectionHeader(stringResource(R.string.section_loan_history)) }
        if (summary.loans.isEmpty()) {
            item(key = "no-loans") {
                Text(stringResource(R.string.loans_none_for_borrower), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            items(items = summary.loans, key = { it.loan.id }) { LoanRow(it) { onOpenLoan(it.loan.id) } }
        }
    }
}

@Composable
private fun MoneyLine(label: String, money: com.daraza.app.domain.model.Money) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = Size.minTouchTarget),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        AmountText(money, style = AmountTextStyle.Compact)
    }
}
