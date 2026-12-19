package com.daraza.app.feature.loan

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.daraza.app.R
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.LoanBalance
import com.daraza.app.domain.model.LoanDetailView
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.ui.components.AmountText
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.LoadingView
import com.daraza.app.ui.components.MessageView
import com.daraza.app.ui.components.ScreenTopBar
import com.daraza.app.ui.components.SectionHeader
import com.daraza.app.ui.components.StatusChip
import com.daraza.app.ui.components.ValueRow
import com.daraza.app.ui.theme.AmountTextStyle
import com.daraza.app.util.CurrencyFormatter
import com.daraza.app.util.DateFormatter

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
    val viewModel: LoanDetailsViewModel = viewModel(factory = LoanDetailsViewModel.factory(container.portfolioRepository, loanId, container.todayTicker.today))
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LoanDetailsScreen(state, actions)
}

@Composable
fun LoanDetailsScreen(state: LoanDetailsUiState, actions: LoanDetailsActions) {
    Column(modifier = Modifier.fillMaxSize()) {
        ScreenTopBar(title = stringResource(R.string.loan_details_title), onBack = actions.onBack)
        val d = state.detail
        when {
            state.isLoading -> LoadingView()
            d == null -> MessageView(stringResource(R.string.loan_not_found_title), stringResource(R.string.loan_not_found_body))
            else -> Details(d, actions)
        }
    }
}

@Composable
private fun Details(d: LoanDetailView, actions: LoanDetailsActions) {
    val balance = d.balance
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

        item(key = "actions") { ActionButtons(d, actions) }

        item(key = "terms") {
            Column {
                SectionHeader(stringResource(R.string.section_loan_terms))
                DarazaCard(modifier = Modifier.fillMaxWidth()) {
                    LoanTermsSummary(
                        borrowerName = null, principal = null, lendingDate = d.loan.lendingDate, loanType = d.loan.loanType,
                        maturityDate = d.loan.maturityDate, configuration = d.currentConfiguration,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ValueRow(stringResource(R.string.label_days_elapsed), pluralStringResource(R.plurals.days_count, d.daysElapsed.toInt(), d.daysElapsed.toInt()))
                    val next = balance?.nextCompoundingDate
                    if (d.currentConfiguration.calculationType == InterestCalculationType.COMPOUND && next != null && d.status.canAccrue()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        ValueRow(stringResource(R.string.label_next_compounding), DateFormatter.format(next))
                    }
                    if (d.configurations.size > 1) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        ValueRow(stringResource(R.string.label_rate_changes), stringResource(R.string.rate_changes_count, d.configurations.size - 1))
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
}

private fun LoanStatus.canAccrue() = this == LoanStatus.ACTIVE || this == LoanStatus.MATURED || this == LoanStatus.OVERDUE

@Composable
private fun Header(d: LoanDetailView, onOpenBorrower: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Text(
                d.borrower.name, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f),
            )
            StatusChip(d.status)
        }
        Text(
            stringResource(R.string.loan_identifier, d.loan.id.take(8).uppercase()),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(R.string.lent_on, DateFormatter.format(d.loan.lendingDate)),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (d.loan.loanType == LoanType.OPEN_ENDED) {
            Text(stringResource(R.string.open_ended_no_maturity), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        } else {
            d.loan.maturityDate?.let {
                Text(stringResource(R.string.due_on, DateFormatter.format(it)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
        OutlinedButton(onClick = { onOpenBorrower(d.borrower.id) }, modifier = Modifier.heightIn(min = Size.minTouchTarget)) {
            Text(stringResource(R.string.action_view_borrower))
        }
    }
}

@Composable
private fun OverdueBanner(d: LoanDetailView, balance: LoanBalance) {
    Surface(color = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer, shape = MaterialTheme.shapes.large) {
        Column(modifier = Modifier.padding(Spacing.md).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            Text(stringResource(R.string.overdue_banner_title), style = MaterialTheme.typography.titleMedium)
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
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer, shape = MaterialTheme.shapes.large) {
        Column(modifier = Modifier.padding(Spacing.md).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            Text(stringResource(R.string.settled_banner_title), style = MaterialTheme.typography.titleMedium)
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
    DarazaCard(modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.label_total_outstanding), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        AmountText(b.totalOutstanding, style = AmountTextStyle.Hero)
        Text(
            stringResource(R.string.balance_as_of, DateFormatter.format(b.asOfDate)),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HorizontalDivider(modifier = Modifier.padding(vertical = Spacing.sm), color = MaterialTheme.colorScheme.outlineVariant)
        MoneyRow(stringResource(R.string.label_original_principal), b.principal)
        MoneyRow(stringResource(R.string.label_outstanding_principal), b.outstandingPrincipal)
        MoneyRow(stringResource(R.string.label_accrued_interest), b.accruedInterest)
        if (d.currentConfiguration.calculationType == InterestCalculationType.COMPOUND || b.capitalizedInterest.isPositive) {
            MoneyRow(stringResource(R.string.label_capitalized_interest), b.capitalizedInterest)
        }
        MoneyRow(stringResource(R.string.label_repayments_received), b.totalRepayments)
    }
}

@Composable
private fun MoneyRow(label: String, money: Money) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = Size.minTouchTarget),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        AmountText(money, style = AmountTextStyle.Compact)
    }
}

@Composable
private fun MessageCard(text: String) {
    DarazaCard(modifier = Modifier.fillMaxWidth()) { Text(text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge) }
}

@Composable
private fun ActionButtons(d: LoanDetailView, a: LoanDetailsActions) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        if (d.canRecordRepayment) {
            Button(onClick = a.onRecordRepayment, modifier = Modifier.fillMaxWidth().heightIn(min = Size.fab)) {
                Text(stringResource(R.string.action_record_repayment), style = MaterialTheme.typography.titleMedium)
            }
            OutlinedButton(onClick = a.onSettle, modifier = Modifier.fillMaxWidth().heightIn(min = Size.fab)) {
                Text(stringResource(R.string.action_settle_loan), style = MaterialTheme.typography.titleMedium)
            }
        } else {
            Text(
                stringResource(if (d.status == LoanStatus.SETTLED) R.string.repayments_closed_settled else R.string.repayments_closed_other),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (d.canEdit) {
            OutlinedButton(onClick = a.onEdit, modifier = Modifier.fillMaxWidth().heightIn(min = Size.minTouchTarget)) { Text(stringResource(R.string.action_edit_loan)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            OutlinedButton(onClick = a.onRepaymentHistory, modifier = Modifier.weight(1f).heightIn(min = Size.minTouchTarget)) {
                Text(stringResource(R.string.action_repayment_history))
            }
            OutlinedButton(onClick = a.onTransactionHistory, modifier = Modifier.weight(1f).heightIn(min = Size.minTouchTarget)) {
                Text(stringResource(R.string.action_transaction_history))
            }
        }
    }
}
