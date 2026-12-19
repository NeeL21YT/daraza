package com.daraza.app.feature.repayment

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.daraza.app.R
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.common.LocalSnackbar
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.PaymentMethod
import com.daraza.app.domain.model.RepaymentPreview
import com.daraza.app.feature.common.labelRes
import com.daraza.app.ui.components.AmountField
import com.daraza.app.ui.components.AmountText
import com.daraza.app.ui.components.ChipRow
import com.daraza.app.ui.components.ConfirmDialog
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.DarazaTextField
import com.daraza.app.ui.components.DateField
import com.daraza.app.ui.components.HintCard
import com.daraza.app.ui.components.InitialAvatar
import com.daraza.app.ui.components.LoadingView
import com.daraza.app.ui.components.MessageView
import com.daraza.app.ui.components.PastelStatTile
import com.daraza.app.ui.components.PillSegmentedTabs
import com.daraza.app.ui.components.ScreenTopBar
import com.daraza.app.ui.components.StatusBadgePill
import com.daraza.app.ui.components.SummaryPreviewBox
import com.daraza.app.ui.components.TileTone
import com.daraza.app.ui.components.asString
import com.daraza.app.ui.theme.AmountTextStyle
import com.daraza.app.ui.theme.DarazaTheme
import com.daraza.app.util.AmountInput
import com.daraza.app.util.CurrencyFormatter
import com.daraza.app.util.DateFormatter

private enum class RepaymentSegment(val labelRes: Int) {
    PARTIAL(R.string.repayment_type_partial),
    FULL(R.string.repayment_type_full),
}

@Composable
fun RepaymentRoute(loanId: String, settle: Boolean, replaceRepaymentId: String?, onBack: () -> Unit, onSaved: () -> Unit) {
    val mode = when {
        replaceRepaymentId != null -> RepaymentMode.CORRECT
        settle -> RepaymentMode.SETTLE
        else -> RepaymentMode.RECORD
    }
    val container = LocalAppContainer.current
    val viewModel: RepaymentViewModel = viewModel(
        factory = RepaymentViewModel.factory(
            loanId, mode, replaceRepaymentId, container.portfolioRepository, container.loanRepository, container.repaymentRepository, container.clock,
        ),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    val saved = stringResource(R.string.repayment_saved)
    val settled = stringResource(R.string.loan_settled_message)
    val corrected = stringResource(R.string.repayment_corrected)
    LaunchedEffect(state.savedRepaymentId) {
        if (state.savedRepaymentId != null) {
            snackbar(
                when {
                    state.mode == RepaymentMode.CORRECT -> corrected
                    state.savedSettledLoan -> settled
                    else -> saved
                },
            )
            viewModel.onEvent(RepaymentEvent.SavedHandled)
            onSaved()
        }
    }
    RepaymentScreen(state, viewModel::onEvent, onBack)
}

@Composable
fun RepaymentScreen(state: RepaymentUiState, onEvent: (RepaymentEvent) -> Unit, onBack: () -> Unit) {
    val ext = DarazaTheme.colors
    val title = when (state.mode) {
        RepaymentMode.RECORD -> R.string.repayment_title
        RepaymentMode.SETTLE -> R.string.settle_title
        RepaymentMode.CORRECT -> R.string.repayment_correct_title
    }
    Column(modifier = Modifier.fillMaxSize().imePadding()) {
        ScreenTopBar(title = stringResource(title), onBack = onBack)
        when {
            state.isLoading -> LoadingView()
            state.loadFailed -> MessageView(stringResource(R.string.loan_not_found_title), stringResource(R.string.loan_not_found_body))
            else -> {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = Spacing.screenHorizontal, vertical = Spacing.sm),
                    verticalArrangement = Arrangement.spacedBy(Spacing.md),
                ) {
                    DarazaCard(modifier = Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                            InitialAvatar(state.borrowerName, size = 44.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    stringResource(R.string.repayment_from, state.borrowerName),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                state.lendingDate?.let {
                                    Text(stringResource(R.string.lent_on, DateFormatter.format(it)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            StatusBadgePill(
                                text = stringResource(R.string.borrower_status_active),
                                containerColor = ext.mintTile,
                                contentColor = ext.onMintTile,
                            )
                        }
                    }

                    state.balanceOnDate?.let { b ->
                        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                            Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                                PastelStatTile(stringResource(R.string.repayment_summary_total_loan), Modifier.weight(1f).fillMaxHeight(), TileTone.SURFACE) {
                                    AmountText(b.principal, style = AmountTextStyle.Tile)
                                }
                                PastelStatTile(stringResource(R.string.repayment_summary_repaid), Modifier.weight(1f).fillMaxHeight(), TileTone.MINT) {
                                    AmountText(b.totalRepayments, style = AmountTextStyle.Tile)
                                }
                            }
                            PastelStatTile(stringResource(R.string.repayment_summary_outstanding), Modifier.fillMaxWidth(), TileTone.AMBER) {
                                AmountText(b.totalOutstanding, style = AmountTextStyle.Standard, color = ext.onAmberTile)
                            }
                        }
                    }

                    if (state.mode == RepaymentMode.CORRECT) HintCard(stringResource(R.string.correct_hint))
                    if (state.mode == RepaymentMode.SETTLE) HintCard(stringResource(R.string.settle_hint))

                    DarazaCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                            AmountField(
                                value = state.amountText, onValueChange = { onEvent(RepaymentEvent.AmountChanged(it)) },
                                label = stringResource(R.string.field_repayment_amount), error = state.amountError.asString(),
                                enabled = state.mode != RepaymentMode.SETTLE,
                            )
                            val b = state.balanceOnDate
                            if (state.mode == RepaymentMode.RECORD && b != null) {
                                val fullText = AmountInput.toFieldText(b.totalOutstanding)
                                val segment = if (state.amountText == fullText) RepaymentSegment.FULL else RepaymentSegment.PARTIAL
                                Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                                    Text(stringResource(R.string.repayment_type_label), style = MaterialTheme.typography.titleSmall)
                                    PillSegmentedTabs(
                                        options = RepaymentSegment.entries,
                                        selected = segment,
                                        label = { stringResource(it.labelRes) },
                                        onSelected = { picked ->
                                            if (picked == RepaymentSegment.FULL) {
                                                onEvent(RepaymentEvent.PayFullAmount)
                                            } else if (state.amountText == fullText) {
                                                onEvent(RepaymentEvent.AmountChanged(""))
                                            }
                                        },
                                    )
                                    OutlinedButton(
                                        onClick = { onEvent(RepaymentEvent.PayFullAmount) },
                                        shape = RoundedCornerShape(50),
                                        modifier = Modifier.heightIn(min = Size.minTouchTarget),
                                    ) {
                                        Text(stringResource(R.string.action_pay_full, CurrencyFormatter.formatInr(b.totalOutstanding.amountInPaise)))
                                    }
                                }
                            }
                            DateField(
                                date = state.date, onDateChange = { onEvent(RepaymentEvent.DateChanged(it)) },
                                label = stringResource(R.string.field_repayment_date), minDate = state.lendingDate, maxDate = state.today,
                            )
                            Text(stringResource(R.string.field_payment_method), style = MaterialTheme.typography.titleSmall)
                            ChipRow(
                                options = PaymentMethod.entries, selected = state.method, label = { stringResource(it.labelRes()) },
                                onSelected = { onEvent(RepaymentEvent.MethodChanged(it)) },
                            )
                        }
                    }

                    // Right under the amount and date: the allocation is what the user must check, so it must be visible while typing.
                    PreviewCard(state)

                    DarazaCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                            DarazaTextField(
                                value = state.reference, onValueChange = { onEvent(RepaymentEvent.ReferenceChanged(it)) },
                                label = stringResource(R.string.field_reference), supportingText = stringResource(R.string.field_optional),
                            )
                            DarazaTextField(
                                value = state.notes, onValueChange = { onEvent(RepaymentEvent.NotesChanged(it)) },
                                label = stringResource(R.string.field_notes), supportingText = stringResource(R.string.field_optional), singleLine = false, minLines = 2,
                            )
                            if (state.mode == RepaymentMode.CORRECT) {
                                DarazaTextField(
                                    value = state.reason, onValueChange = { onEvent(RepaymentEvent.ReasonChanged(it)) },
                                    label = stringResource(R.string.field_correction_reason), error = state.reasonError.asString(),
                                    supportingText = stringResource(R.string.field_correction_reason_help),
                                )
                            }
                        }
                    }
                }
                HorizontalDivider(color = ext.hairlineBorder)
                Button(
                    onClick = { onEvent(RepaymentEvent.ReviewClicked) },
                    enabled = !state.isSubmitting,
                    shape = RoundedCornerShape(50),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.screenHorizontal, vertical = Spacing.sm).heightIn(min = Size.fab),
                ) {
                    Text(
                        stringResource(if (state.mode == RepaymentMode.SETTLE) R.string.action_review_settle else R.string.action_review_repayment),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
        }
    }
    val preview = state.preview
    if (state.showConfirm && preview != null) ConfirmRepaymentDialog(state, preview, onEvent)
}

/** "What will happen": the allocation BEFORE anything is saved. */
@Composable
private fun PreviewCard(state: RepaymentUiState) {
    val p = state.preview
    val b = state.balanceOnDate
    SummaryPreviewBox(
        title = stringResource(R.string.preview_title),
        badgeText = DateFormatter.format(state.date),
        icon = painterResource(R.drawable.ic_receipt),
    ) {
        when {
            state.previewError != null -> Text(state.previewError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge)
            p != null -> {
                Line(R.string.label_outstanding_principal, p.outstandingPrincipalBefore)
                Line(R.string.label_outstanding_interest, p.outstandingInterestBefore)
                HorizontalDivider(color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
                Line(R.string.label_repayment_amount, p.amount, strong = true)
                Line(R.string.label_goes_to_interest, p.toInterest)
                Line(R.string.label_goes_to_principal, p.toPrincipal)
                HorizontalDivider(color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
                Line(R.string.label_remaining_principal, p.remainingPrincipal)
                Line(R.string.label_remaining_interest, p.remainingInterest)
                Line(R.string.label_remaining_total, p.remainingTotal, strong = true)
                if (p.settlesLoan) Text(stringResource(R.string.preview_settles), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = Spacing.xs))
            }
            b != null -> {
                Line(R.string.label_outstanding_principal, b.outstandingPrincipal)
                Line(R.string.label_outstanding_interest, b.totalInterest)
                Line(R.string.label_total_outstanding, b.totalOutstanding, strong = true)
                Text(stringResource(R.string.preview_enter_amount), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.xs))
            }
            else -> Text(stringResource(R.string.preview_enter_amount), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun Line(labelRes: Int, money: Money, strong: Boolean = false) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = Size.minTouchTarget),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        Text(
            stringResource(labelRes),
            style = if (strong) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyLarge,
            fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.weight(1f),
        )
        AmountText(
            money,
            style = if (strong) AmountTextStyle.Standard else AmountTextStyle.Compact,
            color = if (strong) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun ConfirmRepaymentDialog(state: RepaymentUiState, p: RepaymentPreview, onEvent: (RepaymentEvent) -> Unit) {
    val settles = p.settlesLoan
    ConfirmDialog(
        title = stringResource(if (settles) R.string.confirm_settle_title else if (state.mode == RepaymentMode.CORRECT) R.string.confirm_correct_title else R.string.confirm_repayment_title),
        confirmLabel = stringResource(if (settles) R.string.action_settle_now else R.string.action_confirm_save),
        onConfirm = { onEvent(RepaymentEvent.ConfirmClicked) },
        onDismiss = { onEvent(RepaymentEvent.DismissConfirm) },
        isBusy = state.isSubmitting,
        error = state.submitError,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            if (settles) {
                Text(stringResource(R.string.confirm_settle_body, CurrencyFormatter.formatInr(p.amount.amountInPaise)), style = MaterialTheme.typography.bodyLarge)
            } else {
                Text(stringResource(R.string.confirm_repayment_body, CurrencyFormatter.formatInr(p.amount.amountInPaise), state.borrowerName), style = MaterialTheme.typography.bodyLarge)
            }
            Text(stringResource(R.string.confirm_allocation, CurrencyFormatter.formatInr(p.toInterest.amountInPaise), CurrencyFormatter.formatInr(p.toPrincipal.amountInPaise)), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.confirm_remaining, CurrencyFormatter.formatInr(p.remainingTotal.amountInPaise)), style = MaterialTheme.typography.bodyMedium)
        }
    }
}
