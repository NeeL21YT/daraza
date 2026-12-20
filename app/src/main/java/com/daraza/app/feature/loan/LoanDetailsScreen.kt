package com.daraza.app.feature.loan

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.daraza.app.R
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.domain.finance.CollectionScheduleCalculator
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.LoanBalance
import com.daraza.app.domain.model.LoanDetailView
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.Repayment
import com.daraza.app.domain.model.isOpen
import com.daraza.app.ui.components.ConfirmDialog
import com.daraza.app.ui.components.DarazaTextField
import com.daraza.app.ui.components.asString
import com.daraza.app.feature.common.labelRes
import com.daraza.app.ui.components.AmountText
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.EmptyState
import com.daraza.app.ui.components.InitialAvatar
import com.daraza.app.ui.components.LoadingView
import com.daraza.app.ui.components.MessageView
import com.daraza.app.ui.components.PastelStatTile
import com.daraza.app.ui.components.PillSegmentedTabs
import com.daraza.app.ui.components.ScreenTopBar
import com.daraza.app.ui.components.SectionHeader
import com.daraza.app.ui.components.ShareFormatDialog
import com.daraza.app.ui.components.StatusBadgePill
import com.daraza.app.ui.components.StatusChip
import com.daraza.app.ui.components.TileTone
import com.daraza.app.ui.components.TintedCircleIcon
import com.daraza.app.ui.theme.AmountTextStyle
import com.daraza.app.ui.theme.DarazaTheme
import com.daraza.app.util.CurrencyFormatter
import com.daraza.app.util.DateFormatter
import com.daraza.app.util.ShareCardRow
import com.daraza.app.util.ShareCardSpec
import com.daraza.app.util.SummaryShareHelper
import com.daraza.app.util.formatInr
import kotlin.math.max
import kotlin.math.roundToInt

private enum class LoanDetailTab(val labelRes: Int) {
    OVERVIEW(R.string.loan_tab_overview),
    REPAYMENTS(R.string.loan_tab_repayments),
    PROJECTION(R.string.loan_tab_projection),
}

/** Navigation out of the loan-details screen. */
data class LoanDetailsActions(
    val onBack: () -> Unit,
    val onRecordRepayment: () -> Unit,
    val onSettle: () -> Unit,
    val onEdit: () -> Unit,
    val onRepaymentHistory: () -> Unit,
    val onTransactionHistory: () -> Unit,
    val onOpenBorrower: (String) -> Unit,
)

@Composable
fun LoanDetailsRoute(loanId: String, actions: LoanDetailsActions) {
    val container = LocalAppContainer.current
    val viewModel: LoanDetailsViewModel = viewModel(
        factory = LoanDetailsViewModel.factory(
            portfolio = container.portfolioRepository,
            loanId = loanId,
            today = container.todayTicker.today,
            loans = container.loanRepository,
            repayments = container.repaymentRepository,
        ),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val cancel by viewModel.cancel.collectAsStateWithLifecycle()
    LoanDetailsScreen(state, actions, cancel, viewModel::onCancelEvent)
}

@Composable
fun LoanDetailsScreen(
    state: LoanDetailsUiState,
    actions: LoanDetailsActions,
    cancel: CancelLoanState = CancelLoanState(),
    onCancelEvent: (CancelLoanEvent) -> Unit = {},
) {
    val context = LocalContext.current
    val snackbar = com.daraza.app.core.common.LocalSnackbar.current
    var showSharePicker by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        ScreenTopBar(
            title = stringResource(R.string.loan_details_title),
            onBack = actions.onBack,
            actions = {
                val d = state.detail
                if (d != null && d.balance != null) {
                    IconButton(onClick = { showSharePicker = true }, modifier = Modifier.size(Size.minTouchTarget)) {
                        Icon(Icons.Filled.Share, contentDescription = stringResource(R.string.borrower_share_action))
                    }
                }
                if (d != null && d.canEdit) {
                    IconButton(onClick = actions.onEdit, modifier = Modifier.size(Size.minTouchTarget)) {
                        Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.action_edit_loan))
                    }
                }
            },
        )
        val d = state.detail
        when {
            state.isLoading -> LoadingView()
            d == null -> MessageView(stringResource(R.string.loan_not_found_title), stringResource(R.string.loan_not_found_body))
            else -> Details(d, state.repayments, state.projections, actions, state.canCancel) { onCancelEvent(CancelLoanEvent.Open) }
        }
    }

    if (cancel.visible) CancelLoanDialog(cancel, onCancelEvent)

    val d = state.detail
    val balance = d?.balance
    if (showSharePicker && d != null && balance != null) {
        val noAppMsg = stringResource(R.string.borrower_no_app_for_action)
        val subject = stringResource(R.string.borrower_share_subject, d.borrower.name)
        val dueLine = if (d.loan.loanType == LoanType.OPEN_ENDED) {
            stringResource(R.string.open_ended_no_maturity)
        } else {
            d.loan.maturityDate?.let { stringResource(R.string.due_on, DateFormatter.format(it)) }.orEmpty()
        }
        val plain = buildString {
            append("${d.borrower.name} · ${stringResource(R.string.loan_identifier, d.loan.id.take(8).uppercase())}\n")
            append("${stringResource(R.string.label_original_principal)}: ${balance.principal.formatInr()}\n")
            append("${stringResource(R.string.label_repayments_received)}: ${balance.totalRepayments.formatInr()}\n")
            append("${stringResource(R.string.label_accrued_interest)}: ${balance.accruedInterest.formatInr()}\n")
            append("${stringResource(R.string.label_total_outstanding)}: ${balance.totalOutstanding.formatInr()}")
        }
        val spec = ShareCardSpec(
            brandTitle = stringResource(R.string.app_name),
            headerTitle = d.borrower.name,
            headerSubtitle = stringResource(R.string.loan_identifier, d.loan.id.take(8).uppercase()),
            highlightLabel = stringResource(R.string.label_total_outstanding),
            highlightValue = balance.totalOutstanding.formatInr(),
            rows = listOfNotNull(
                ShareCardRow(stringResource(R.string.label_original_principal), balance.principal.formatInr()),
                ShareCardRow(stringResource(R.string.label_outstanding_principal), balance.outstandingPrincipal.formatInr()),
                ShareCardRow(stringResource(R.string.label_accrued_interest), balance.accruedInterest.formatInr()),
                ShareCardRow(stringResource(R.string.label_repayments_received), balance.totalRepayments.formatInr()),
                ShareCardRow(stringResource(R.string.lent_on, "").trimEnd(), DateFormatter.format(d.loan.lendingDate)),
                dueLine.takeIf { it.isNotBlank() }?.let { ShareCardRow(stringResource(R.string.section_loan_terms), it) },
            ),
            footer = "${stringResource(R.string.share_card_footer)} · ${stringResource(R.string.share_card_as_of, DateFormatter.format(balance.asOfDate))}",
            subject = subject,
            plainTextBody = plain,
        )
        ShareFormatDialog(
            onShareImage = { SummaryShareHelper.shareAsImage(context, spec, subject, noAppMsg, snackbar) },
            onShareText = { SummaryShareHelper.shareAsText(context, spec, subject, noAppMsg, snackbar) },
            onDismiss = { showSharePicker = false },
        )
    }
}

/**
 * The reason is kept in this composable's own state, not in the ViewModel: every keystroke is applied to the field
 * immediately, whatever the keyboard (including predictive and Hindi input). It is handed over once, on confirm.
 */
@Composable
private fun CancelLoanDialog(cancel: CancelLoanState, onEvent: (CancelLoanEvent) -> Unit) {
    var reason by rememberSaveable { mutableStateOf("") }
    var showRequired by rememberSaveable { mutableStateOf(false) }
    ConfirmDialog(
        title = stringResource(R.string.cancel_loan_title),
        confirmLabel = stringResource(R.string.cancel_loan_confirm),
        dismissLabel = stringResource(R.string.cancel_loan_keep),
        onConfirm = {
            if (reason.isBlank()) showRequired = true else onEvent(CancelLoanEvent.Confirm(reason))
        },
        onDismiss = { onEvent(CancelLoanEvent.Dismiss) },
        isBusy = cancel.isWorking,
        error = cancel.error.asString(),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Text(stringResource(R.string.cancel_loan_body), style = MaterialTheme.typography.bodyLarge)
            DarazaTextField(
                value = reason,
                onValueChange = { reason = it; showRequired = false },
                label = stringResource(R.string.field_cancel_reason),
                error = if (showRequired) stringResource(R.string.error_reason_required) else null,
                enabled = !cancel.isWorking,
            )
        }
    }
}

@Composable
private fun Details(
    d: LoanDetailView,
    repayments: List<Repayment>,
    projections: List<LoanBalance>,
    actions: LoanDetailsActions,
    canCancel: Boolean,
    onCancelLoan: () -> Unit,
) {
    val balance = d.balance
    var selectedTab by remember { mutableStateOf(LoanDetailTab.OVERVIEW) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal, vertical = Spacing.sm),
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        item(key = "header") { Header(d, actions.onOpenBorrower) }

        if (d.status == LoanStatus.OVERDUE && balance != null) item(key = "overdue") { OverdueBanner(d, balance) }
        if (d.status == LoanStatus.SETTLED) item(key = "settled") { SettledBanner(d) }

        item(key = "balance") {
            if (balance == null) {
                MessageCard(d.error?.message ?: stringResource(R.string.balance_unavailable))
            } else {
                BalanceCard(d, balance)
            }
        }

        item(key = "actions") { ActionButtons(d, actions, canCancel, onCancelLoan) }

        item(key = "tabs") {
            PillSegmentedTabs(
                options = LoanDetailTab.entries,
                selected = selectedTab,
                label = { stringResource(it.labelRes) },
                onSelected = { selectedTab = it },
            )
        }

        when (selectedTab) {
            LoanDetailTab.OVERVIEW -> {
                dueDateBalance(d, balance, projections)?.let { due ->
                    item(key = "due-date") { DueDateCard(due) }
                }
                item(key = "terms") {
                    Column {
                        SectionHeader(stringResource(R.string.section_loan_terms))
                        DarazaCard(modifier = Modifier.fillMaxWidth()) {
                            LoanTermsSummary(
                                borrowerName = null, principal = null, lendingDate = d.loan.lendingDate, loanType = d.loan.loanType,
                                maturityDate = d.loan.maturityDate, configuration = d.currentConfiguration,
                            )
                            HorizontalDivider(color = DarazaTheme.colors.hairlineBorder)
                            TermIconRow(
                                icon = painterResource(R.drawable.ic_hourglass),
                                label = stringResource(R.string.label_days_elapsed),
                                value = pluralStringResource(R.plurals.days_count, d.daysElapsed.toInt(), d.daysElapsed.toInt()),
                            )
                            val next = balance?.nextCompoundingDate
                            if (d.currentConfiguration.calculationType == InterestCalculationType.COMPOUND && next != null && d.status.canAccrue()) {
                                HorizontalDivider(color = DarazaTheme.colors.hairlineBorder)
                                TermIconRow(
                                    icon = painterResource(R.drawable.ic_calendar),
                                    label = stringResource(R.string.label_next_compounding),
                                    value = DateFormatter.format(next),
                                )
                            }
                            val latestRepaymentDate = repayments.asSequence().filter { !it.isReversed }.maxOfOrNull { it.repaymentDate }
                            val nextCollect = CollectionScheduleCalculator.nextCollectDateForLoan(
                                loan = d.loan,
                                config = d.currentConfiguration,
                                status = d.status,
                                latestRepaymentDate = latestRepaymentDate,
                                asOf = d.asOf,
                            )
                            if (nextCollect != null) {
                                HorizontalDivider(color = DarazaTheme.colors.hairlineBorder)
                                TermIconRow(
                                    icon = painterResource(R.drawable.ic_bell),
                                    label = stringResource(R.string.reminders_next_collect_label),
                                    value = DateFormatter.format(nextCollect),
                                )
                            }
                            if (d.configurations.size > 1) {
                                HorizontalDivider(color = DarazaTheme.colors.hairlineBorder)
                                TermIconRow(
                                    icon = painterResource(R.drawable.ic_percent),
                                    label = stringResource(R.string.label_rate_changes),
                                    value = stringResource(R.string.rate_changes_count, d.configurations.size - 1),
                                )
                            }
                        }
                    }
                }
                d.loan.notes?.let { notes ->
                    item(key = "notes") {
                        Column {
                            SectionHeader(stringResource(R.string.field_notes))
                            DarazaCard(modifier = Modifier.fillMaxWidth()) { Text(notes, style = MaterialTheme.typography.bodyLarge) }
                        }
                    }
                }
            }
            LoanDetailTab.REPAYMENTS -> {
                if (repayments.isEmpty()) {
                    item(key = "no-repayments") {
                        DarazaCard(modifier = Modifier.fillMaxWidth()) {
                            EmptyState(
                                icon = painterResource(R.drawable.ic_arrow_down),
                                title = stringResource(R.string.repayments_empty_title),
                                message = stringResource(R.string.repayments_empty_body),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                } else {
                    items(count = repayments.size, key = { idx -> repayments[idx].id }) { idx ->
                        InlineRepaymentCard(repayments[idx], actions.onRepaymentHistory)
                    }
                }
            }
            LoanDetailTab.PROJECTION -> {
                if (projections.isEmpty()) {
                    item(key = "no-projections") {
                        DarazaCard(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = stringResource(if (d.status == LoanStatus.SETTLED) R.string.repayments_closed_settled else R.string.estimate_unavailable),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    item(key = "projection-card") {
                        DarazaCard(modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.estimate_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(stringResource(R.string.estimate_disclaimer), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = Spacing.xs))
                            projections.forEachIndexed { idx, p ->
                                if (idx > 0) HorizontalDivider(color = DarazaTheme.colors.hairlineBorder)
                                Column(modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.xs)) {
                                    Text(DateFormatter.format(p.asOfDate), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                    MoneyRow(stringResource(R.string.label_outstanding_principal), p.outstandingPrincipal)
                                    MoneyRow(stringResource(R.string.label_interest_owed), p.totalInterest)
                                    MoneyRow(stringResource(R.string.label_total_outstanding), p.totalOutstanding, strong = true)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineRepaymentCard(r: Repayment, onManage: () -> Unit) {
    val ext = DarazaTheme.colors
    DarazaCard(onClick = onManage, modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            TintedCircleIcon(
                icon = painterResource(R.drawable.ic_arrow_down),
                containerColor = if (r.isReversed) ext.roseTile else ext.mintTile,
                contentColor = if (r.isReversed) ext.onRoseTile else ext.onMintTile,
                size = 38.dp,
                iconSize = 18.dp,
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(DateFormatter.format(r.repaymentDate), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    stringResource(R.string.repayment_row_split, CurrencyFormatter.formatInr(r.allocationToInterest.amountInPaise), CurrencyFormatter.formatInr(r.allocationToPrincipal.amountInPaise)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                AmountText(r.amount, style = AmountTextStyle.Compact, color = if (r.isReversed) ext.expenseText else ext.incomeText)
                if (r.isReversed) {
                    StatusBadgePill(stringResource(R.string.repayment_reversed_tag), ext.roseTile, ext.onRoseTile)
                }
            }
        }
    }
}

private fun LoanStatus.canAccrue() = this == LoanStatus.ACTIVE || this == LoanStatus.MATURED || this == LoanStatus.OVERDUE

@Composable
private fun Header(d: LoanDetailView, onOpenBorrower: (String) -> Unit) {
    val ext = DarazaTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        DarazaCard(onClick = { onOpenBorrower(d.borrower.id) }, modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                InitialAvatar(d.borrower.name, size = 46.dp)
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(d.borrower.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    val phone = d.borrower.phoneNumber
                    if (phone != null) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(Icons.Filled.Phone, contentDescription = null, modifier = Modifier.size(13.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(phone, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        Text(stringResource(R.string.action_view_borrower), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = stringResource(R.string.action_view_borrower), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = ext.mintTile,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(Spacing.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                TintedCircleIcon(
                    icon = painterResource(R.drawable.ic_receipt),
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = ext.onMintTile,
                    size = 42.dp,
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        stringResource(R.string.loan_identifier, d.loan.id.take(8).uppercase()),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        stringResource(R.string.lent_on, DateFormatter.format(d.loan.lendingDate)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (d.loan.loanType == LoanType.OPEN_ENDED) {
                        Text(stringResource(R.string.open_ended_no_maturity), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    } else {
                        d.loan.maturityDate?.let {
                            Text(stringResource(R.string.due_on, DateFormatter.format(it)), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                StatusChip(d.status)
            }
        }
    }
}

@Composable
private fun OverdueBanner(d: LoanDetailView, balance: LoanBalance) {
    val ext = DarazaTheme.colors
    Surface(
        color = ext.roseTile,
        contentColor = ext.onRoseTile,
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, ext.onRoseTile.copy(alpha = 0.25f)),
    ) {
        Column(modifier = Modifier.padding(Spacing.md).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            Text(stringResource(R.string.overdue_banner_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                stringResource(
                    R.string.overdue_banner_body,
                    d.loan.maturityDate?.let(DateFormatter::format).orEmpty(),
                    CurrencyFormatter.formatInr(balance.amountOverdue.amountInPaise),
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun SettledBanner(d: LoanDetailView) {
    val ext = DarazaTheme.colors
    Surface(
        color = ext.tealTile,
        contentColor = ext.onTealTile,
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, ext.onTealTile.copy(alpha = 0.22f)),
    ) {
        Column(modifier = Modifier.padding(Spacing.md).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            Text(stringResource(R.string.settled_banner_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                d.settledOn?.let { stringResource(R.string.settled_banner_body, DateFormatter.format(it)) } ?: stringResource(R.string.settled_banner_body_unknown),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(stringResource(R.string.settled_no_more_repayments), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun BalanceCard(d: LoanDetailView, b: LoanBalance) {
    val ext = DarazaTheme.colors
    val repaidPaise = b.totalRepayments.amountInPaise.coerceAtLeast(0L)
    val totalNeededPaise = max(1L, repaidPaise + b.totalOutstanding.amountInPaise.coerceAtLeast(0L))
    val progress = (repaidPaise.toFloat() / totalNeededPaise.toFloat()).coerceIn(0f, 1f)
    val pct = (progress * 100f).roundToInt()

    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        DarazaCard(modifier = Modifier.fillMaxWidth()) {
            Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                PastelStatTile(stringResource(R.string.label_original_principal), Modifier.weight(1f).fillMaxHeight(), TileTone.SURFACE) {
                    AmountText(b.principal, style = AmountTextStyle.Tile)
                }
                PastelStatTile(stringResource(R.string.label_repayments_received), Modifier.weight(1f).fillMaxHeight(), TileTone.MINT) {
                    AmountText(b.totalRepayments, style = AmountTextStyle.Tile)
                }
            }
            Spacer(Modifier.height(Spacing.xs))
            PastelStatTile(stringResource(R.string.label_total_outstanding), Modifier.fillMaxWidth(), TileTone.AMBER) {
                AmountText(b.totalOutstanding, style = AmountTextStyle.Standard, color = ext.onAmberTile)
            }
            Row(modifier = Modifier.fillMaxWidth().padding(top = Spacing.sm), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.loan_progress_label, pct), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(stringResource(R.string.balance_as_of, DateFormatter.format(b.asOfDate)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = Spacing.xs)
                    .height(10.dp)
                    .clip(RoundedCornerShape(50)),
                color = MaterialTheme.colorScheme.primary,
                trackColor = ext.mintTile,
            )
            HorizontalDivider(modifier = Modifier.padding(vertical = Spacing.xs), color = ext.hairlineBorder)
            MoneyRow(stringResource(R.string.label_total_outstanding), b.totalOutstanding, strong = true)
            MoneyRow(stringResource(R.string.label_outstanding_principal), b.outstandingPrincipal)
            MoneyRow(stringResource(R.string.label_accrued_interest), b.accruedInterest)
            if (d.currentConfiguration.calculationType == InterestCalculationType.COMPOUND || b.capitalizedInterest.isPositive) {
                MoneyRow(stringResource(R.string.label_capitalized_interest), b.capitalizedInterest)
            }
        }
    }
}

/**
 * The loan's balance on its due date, taken from the engine's projections (or today's balance when it is due today).
 * Null for settled loans, loans without a due date, and loans already past it, where the overdue banner and balance say it all.
 */
private fun dueDateBalance(d: LoanDetailView, balance: LoanBalance?, projections: List<LoanBalance>): LoanBalance? {
    val due = d.loan.maturityDate ?: return null
    if (!d.status.isOpen) return null
    return projections.firstOrNull { it.asOfDate == due }
        ?: balance?.takeIf { it.asOfDate == due }
}

/** What the loan will be worth on its due date: principal, all interest earned by then, and the two added together. */
@Composable
private fun DueDateCard(due: LoanBalance) {
    // Interest already paid plus interest still owed on the due date is the loan's whole interest by then.
    val totalInterest = due.interestPaid + due.totalInterest
    val totalReceivable = due.principal + totalInterest
    Column {
        SectionHeader(stringResource(R.string.estimate_at_maturity, DateFormatter.format(due.asOfDate)))
        DarazaCard(modifier = Modifier.fillMaxWidth()) {
            MoneyRow(stringResource(R.string.label_original_principal), due.principal)
            MoneyRow(stringResource(R.string.label_total_interest_by_due), totalInterest)
            HorizontalDivider(color = DarazaTheme.colors.hairlineBorder)
            MoneyRow(stringResource(R.string.label_principal_plus_interest), totalReceivable, strong = true)
            if (due.totalRepayments.isPositive) {
                MoneyRow(stringResource(R.string.label_still_to_receive), due.totalOutstanding)
            }
            Text(
                stringResource(R.string.loan_due_card_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = Spacing.xs),
            )
        }
    }
}

@Composable
private fun MoneyRow(label: String, money: Money, strong: Boolean = false) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = Size.minTouchTarget),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        Text(
            label,
            style = if (strong) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyLarge,
            fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.weight(1f),
        )
        AmountText(money, style = if (strong) AmountTextStyle.Standard else AmountTextStyle.Compact)
    }
}

@Composable
private fun TermIconRow(icon: androidx.compose.ui.graphics.painter.Painter, label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = Size.minTouchTarget).padding(vertical = Spacing.xxs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Icon(painter = icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun MessageCard(text: String) {
    DarazaCard(modifier = Modifier.fillMaxWidth()) { Text(text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge) }
}

@Composable
private fun ActionButtons(d: LoanDetailView, a: LoanDetailsActions, canCancel: Boolean, onCancelLoan: () -> Unit) {
    val twoUpPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xs)
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        if (d.canRecordRepayment) {
            Row(
                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                Button(
                    onClick = a.onRecordRepayment,
                    shape = RoundedCornerShape(50),
                    contentPadding = twoUpPadding,
                    modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = Size.fab),
                ) {
                    Text(
                        text = stringResource(R.string.action_record_repayment),
                        style = MaterialTheme.typography.titleSmall,
                        textAlign = TextAlign.Center,
                    )
                }
                OutlinedButton(
                    onClick = a.onSettle,
                    shape = RoundedCornerShape(50),
                    contentPadding = twoUpPadding,
                    modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = Size.fab),
                ) {
                    Text(
                        text = stringResource(R.string.action_settle_loan),
                        style = MaterialTheme.typography.titleSmall,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        } else {
            Text(
                stringResource(if (d.status == LoanStatus.SETTLED) R.string.repayments_closed_settled else R.string.repayments_closed_other),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (d.canEdit) {
            OutlinedButton(onClick = a.onEdit, shape = RoundedCornerShape(50), modifier = Modifier.fillMaxWidth().heightIn(min = Size.fab)) {
                Text(stringResource(R.string.action_edit_loan), textAlign = TextAlign.Center)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            OutlinedButton(
                onClick = a.onRepaymentHistory,
                shape = RoundedCornerShape(50),
                contentPadding = twoUpPadding,
                modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = Size.fab),
            ) {
                Text(stringResource(R.string.action_repayment_history), textAlign = TextAlign.Center)
            }
            OutlinedButton(
                onClick = a.onTransactionHistory,
                shape = RoundedCornerShape(50),
                contentPadding = twoUpPadding,
                modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = Size.fab),
            ) {
                Text(stringResource(R.string.action_transaction_history), textAlign = TextAlign.Center)
            }
        }
        if (canCancel) {
            OutlinedButton(
                onClick = onCancelLoan,
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
                modifier = Modifier.fillMaxWidth().heightIn(min = Size.fab),
            ) {
                Text(stringResource(R.string.action_cancel_loan), textAlign = TextAlign.Center)
            }
        }
    }
}
