package com.daraza.app.feature.repayment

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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDecoration
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.daraza.app.R
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.common.LocalSnackbar
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.Repayment
import com.daraza.app.feature.common.labelRes
import com.daraza.app.ui.components.AmountText
import com.daraza.app.ui.components.ConfirmDialog
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.DarazaTextField
import com.daraza.app.ui.components.EmptyState
import com.daraza.app.ui.components.LoadingView
import com.daraza.app.ui.components.ScreenTopBar
import com.daraza.app.ui.components.StatusBadgePill
import com.daraza.app.ui.components.TintedCircleIcon
import com.daraza.app.ui.components.ValueRow
import com.daraza.app.ui.theme.AmountTextStyle
import com.daraza.app.ui.theme.DarazaTheme
import com.daraza.app.util.DateFormatter

@Composable
fun RepaymentHistoryRoute(loanId: String, onBack: () -> Unit, onCorrect: (String) -> Unit) {
    val container = LocalAppContainer.current
    val viewModel: RepaymentHistoryViewModel = viewModel(
        factory = RepaymentHistoryViewModel.factory(container.portfolioRepository, container.repaymentRepository, loanId, container.todayTicker.today),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    LaunchedEffect(state.error) { state.error?.let { snackbar(it); viewModel.onEvent(RepaymentHistoryEvent.ErrorShown) } }
    RepaymentHistoryScreen(state, viewModel::onEvent, onBack, onCorrect)
}

@Composable
fun RepaymentHistoryScreen(state: RepaymentHistoryUiState, onEvent: (RepaymentHistoryEvent) -> Unit, onBack: () -> Unit, onCorrect: (String) -> Unit) {
    Column(modifier = Modifier.fillMaxSize()) {
        ScreenTopBar(title = stringResource(R.string.repayment_history_title), onBack = onBack)
        when {
            state.isLoading -> LoadingView()
            state.repayments.isEmpty() -> Column(Modifier.fillMaxSize().padding(Spacing.lg), verticalArrangement = Arrangement.Center) {
                EmptyState(painterResource(R.drawable.ic_nav_ledger), stringResource(R.string.repayments_empty_title), stringResource(R.string.repayments_empty_body), Modifier.fillMaxWidth())
            }
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal, vertical = Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                items(items = state.repayments, key = { it.id }) { r -> RepaymentRow(r) { onEvent(RepaymentHistoryEvent.Open(r)) } }
            }
        }
    }
    state.selected?.let { r ->
        RepaymentDetailDialog(
            repayment = r,
            canCorrect = r.id == state.latestActiveId && !r.isReversed && state.loanStatus != LoanStatus.CANCELLED,
            onDismiss = { onEvent(RepaymentHistoryEvent.CloseDetail) },
            onCorrect = { onEvent(RepaymentHistoryEvent.CloseDetail); onCorrect(r.id) },
            onReverse = { onEvent(RepaymentHistoryEvent.ReverseClicked) },
        )
        if (state.showReverse) ReverseRepaymentDialog(state.isWorking, onEvent)
    }
}

/**
 * The reason is kept in this dialog's own state and handed over once, on confirm. Routing each keystroke through the
 * ViewModel's flow made the text arrive late, so typing could drop characters or move the cursor.
 */
@Composable
private fun ReverseRepaymentDialog(isWorking: Boolean, onEvent: (RepaymentHistoryEvent) -> Unit) {
    var reason by rememberSaveable { mutableStateOf("") }
    var showRequired by rememberSaveable { mutableStateOf(false) }
    ConfirmDialog(
        title = stringResource(R.string.reverse_confirm_title),
        confirmLabel = stringResource(R.string.action_reverse),
        onConfirm = { if (reason.isBlank()) showRequired = true else onEvent(RepaymentHistoryEvent.ConfirmReverse(reason)) },
        onDismiss = { onEvent(RepaymentHistoryEvent.DismissReverse) },
        isBusy = isWorking,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Text(stringResource(R.string.reverse_confirm_body), style = MaterialTheme.typography.bodyLarge)
            DarazaTextField(
                value = reason,
                onValueChange = { reason = it; showRequired = false },
                label = stringResource(R.string.field_correction_reason),
                error = if (showRequired) stringResource(R.string.error_reason_required) else null,
                enabled = !isWorking,
            )
        }
    }
}

@Composable
private fun RepaymentRow(r: Repayment, onClick: () -> Unit) {
    val ext = DarazaTheme.colors
    DarazaCard(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            TintedCircleIcon(
                icon = painterResource(R.drawable.ic_arrow_down),
                containerColor = if (r.isReversed) ext.roseTile else ext.mintTile,
                contentColor = if (r.isReversed) ext.onRoseTile else ext.onMintTile,
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                Text(DateFormatter.format(r.repaymentDate), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.repayment_row_split, com.daraza.app.util.CurrencyFormatter.formatInr(r.allocationToInterest.amountInPaise), com.daraza.app.util.CurrencyFormatter.formatInr(r.allocationToPrincipal.amountInPaise)),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(r.paymentMethod.labelRes()) + (r.reference?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (r.isReversed) {
                    StatusBadgePill(stringResource(R.string.repayment_reversed_tag), ext.roseTile, ext.onRoseTile)
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(stringResource(R.string.label_received), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                AmountText(
                    r.amount,
                    style = AmountTextStyle.Compact.copy(textDecoration = if (r.isReversed) TextDecoration.LineThrough else TextDecoration.None),
                    color = if (r.isReversed) ext.expenseText else ext.incomeText,
                )
            }
        }
    }
}

@Composable
private fun RepaymentDetailDialog(repayment: Repayment, canCorrect: Boolean, onDismiss: () -> Unit, onCorrect: () -> Unit, onReverse: () -> Unit) {
    val fmt = com.daraza.app.util.CurrencyFormatter::formatInr
    val ext = DarazaTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Text(stringResource(R.string.repayment_detail_title, DateFormatter.format(repayment.repaymentDate)), modifier = Modifier.weight(1f))
                StatusBadgePill(
                    text = stringResource(if (repayment.isReversed) R.string.repayment_reversed_tag else R.string.tx_status_completed),
                    containerColor = if (repayment.isReversed) ext.roseTile else ext.mintTile,
                    contentColor = if (repayment.isReversed) ext.onRoseTile else ext.onMintTile,
                )
            }
        },
        text = {
            Column {
                ValueRow(stringResource(R.string.label_received), fmt(repayment.amount.amountInPaise))
                HorizontalDivider(color = ext.hairlineBorder)
                ValueRow(stringResource(R.string.label_goes_to_interest), fmt(repayment.allocationToInterest.amountInPaise))
                ValueRow(stringResource(R.string.label_goes_to_principal), fmt(repayment.allocationToPrincipal.amountInPaise))
                HorizontalDivider(color = ext.hairlineBorder)
                ValueRow(stringResource(R.string.field_payment_method), stringResource(repayment.paymentMethod.labelRes()))
                repayment.reference?.let { ValueRow(stringResource(R.string.field_reference), it) }
                repayment.notes?.let { ValueRow(stringResource(R.string.field_notes), it) }
                ValueRow(stringResource(R.string.label_recorded_on), DateFormatter.format(repayment.createdAt))
                repayment.reversedAt?.let { ValueRow(stringResource(R.string.repayment_reversed_tag), DateFormatter.format(it)) }
                if (!repayment.isReversed && !canCorrect) {
                    Text(stringResource(R.string.correct_only_latest), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.xs))
                }
            }
        },
        confirmButton = {
            if (canCorrect) Button(onClick = onCorrect, shape = androidx.compose.foundation.shape.RoundedCornerShape(50), modifier = Modifier.heightIn(min = Size.minTouchTarget)) { Text(stringResource(R.string.action_correct_repayment)) }
            else TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
        },
        dismissButton = {
            if (canCorrect) {
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                    TextButton(onClick = onReverse) { Text(stringResource(R.string.action_reverse)) }
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
                }
            }
        },
    )
}
