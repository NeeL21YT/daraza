package com.daraza.app.feature.analytics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.daraza.app.R
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.Money
import com.daraza.app.ui.components.AmountText
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.EmptyState
import com.daraza.app.ui.components.LoadingView
import com.daraza.app.ui.components.SectionHeader
import com.daraza.app.ui.components.ChipRow
import com.daraza.app.ui.theme.AmountTextStyle
import com.daraza.app.util.CurrencyFormatter
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted

@Composable
fun AnalyticsRoute() {
    val container = LocalAppContainer.current
    val vm: AnalyticsViewModel = viewModel(factory = AnalyticsViewModel.factory(container.portfolioRepository, container.todayTicker.today))
    val state by vm.uiState.collectAsStateWithLifecycle()
    AnalyticsScreen(state, vm::selectPeriod)
}

@Composable
fun AnalyticsScreen(state: AnalyticsUiState, onPeriodSelected: (ReportingPeriod) -> Unit) {
    if (state.isLoading) {
        LoadingView()
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal, vertical = Spacing.md),
        verticalArrangement = Arrangement.spacedBy(Spacing.lg),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                Text(stringResource(R.string.analytics_title), style = MaterialTheme.typography.headlineMedium)
                Text(stringResource(R.string.analytics_subtitle), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item {
            ChipRow(
                options = ReportingPeriod.entries,
                selected = state.period,
                label = { it.label },
                onSelected = onPeriodSelected,
            )
            Text(state.periodDescription, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.xs))
        }
        item { PortfolioSection(state) }
        item { MoneyMovementSection(state) }
        item { ActivitySection(state) }
        item { TrendSection(state) }
    }
}

@Composable
private fun PortfolioSection(state: AnalyticsUiState) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        SectionHeader(stringResource(R.string.analytics_portfolio_overview))
        DarazaCard(modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.total_outstanding), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            AmountText(state.totalOutstanding, style = AmountTextStyle.Hero)
            MetricRow(stringResource(R.string.principal_outstanding), state.principalOutstanding)
            MetricRow(stringResource(R.string.outstanding_interest), state.outstandingInterest)
            Text(stringResource(R.string.analytics_balance_period_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun MoneyMovementSection(state: AnalyticsUiState) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        SectionHeader(stringResource(R.string.analytics_money_movement))
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), modifier = Modifier.fillMaxWidth()) {
            MetricCard(stringResource(R.string.total_principal_lent), state.totalLent, Modifier.weight(1f))
            MetricCard(stringResource(R.string.total_repayments), state.totalRepayments, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), modifier = Modifier.fillMaxWidth()) {
            MetricCard(stringResource(R.string.interest_collected), state.interestCollected, Modifier.weight(1f))
            MetricCard(stringResource(R.string.total_accrued_interest), state.totalAccruedInterest, Modifier.weight(1f))
        }
        Text(stringResource(R.string.analytics_interest_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ActivitySection(state: AnalyticsUiState) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        SectionHeader(stringResource(R.string.analytics_activity))
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), modifier = Modifier.fillMaxWidth()) {
            CountCard(stringResource(R.string.active_loans), state.activeLoans, Modifier.weight(1f))
            CountCard(stringResource(R.string.active_borrowers), state.activeBorrowers, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), modifier = Modifier.fillMaxWidth()) {
            CountCard(stringResource(R.string.overdue_loans), state.overdueLoans, Modifier.weight(1f))
            CountCard(stringResource(R.string.analytics_closed_loans), state.closedLoans, Modifier.weight(1f))
        }
        state.largestActiveLoan?.let { (name, amount) ->
            DarazaCard(modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.analytics_largest_active_loan), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(name, style = MaterialTheme.typography.titleMedium)
                AmountText(amount, style = AmountTextStyle.Standard)
            }
        }
    }
}

@Composable
private fun TrendSection(state: AnalyticsUiState) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        SectionHeader(stringResource(R.string.analytics_trends))
        DarazaCard(modifier = Modifier.fillMaxWidth()) {
            if (state.monthlyActivity.isEmpty()) {
                EmptyState(icon = painterResource(R.drawable.ic_nav_ledger), title = stringResource(R.string.analytics_empty_title), message = stringResource(R.string.analytics_empty_body), modifier = Modifier.fillMaxWidth())
            } else {
                Text(stringResource(R.string.analytics_monthly_activity), style = MaterialTheme.typography.titleMedium)
                state.monthlyActivity.forEach { month ->
                    Row(modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.xs)) {
                        Text(month.month, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        Text(month.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        Text(stringResource(R.string.analytics_rankings_basis), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun MetricCard(label: String, value: Money, modifier: Modifier) {
    DarazaCard(modifier = modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        AmountText(value, style = AmountTextStyle.Compact)
    }
}

@Composable
private fun CountCard(label: String, value: Int, modifier: Modifier) {
    DarazaCard(modifier = modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value.toString(), style = AmountTextStyle.Standard)
    }
}

@Composable
private fun MetricRow(label: String, value: Money) {
    Row(modifier = Modifier.fillMaxWidth().heightIn(min = Size.minTouchTarget)) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        AmountText(value, style = AmountTextStyle.Compact)
    }
}

enum class ReportingPeriod(val label: String) {
    TODAY("Today"), THIS_WEEK("This week"), THIS_MONTH("This month"), LAST_MONTH("Last month"), LAST_3_MONTHS("Last 3 months"), LAST_6_MONTHS("Last 6 months"), THIS_YEAR("This year"), PREVIOUS_YEAR("Previous year"), ALL_TIME("All time");
    fun range(today: LocalDate): ClosedRange<LocalDate> = when (this) {
        TODAY -> today..today
        THIS_WEEK -> today.minusDays((today.dayOfWeek.value - 1).toLong())..today
        THIS_MONTH -> today.withDayOfMonth(1)..today
        LAST_MONTH -> today.withDayOfMonth(1).minusMonths(1)..today.withDayOfMonth(1).minusDays(1)
        LAST_3_MONTHS -> today.withDayOfMonth(1).minusMonths(2)..today
        LAST_6_MONTHS -> today.withDayOfMonth(1).minusMonths(5)..today
        THIS_YEAR -> today.withDayOfYear(1)..today
        PREVIOUS_YEAR -> today.withDayOfYear(1).minusYears(1)..today.withDayOfYear(1).minusDays(1)
        ALL_TIME -> LocalDate.MIN..today
    }
}

data class MonthlyActivity(val month: String, val description: String)
data class AnalyticsUiState(
    val isLoading: Boolean = true,
    val period: ReportingPeriod = ReportingPeriod.THIS_MONTH,
    val periodDescription: String = "",
    val totalOutstanding: Money = Money.ZERO,
    val principalOutstanding: Money = Money.ZERO,
    val outstandingInterest: Money = Money.ZERO,
    val totalLent: Money = Money.ZERO,
    val totalRepayments: Money = Money.ZERO,
    val interestCollected: Money = Money.ZERO,
    val totalAccruedInterest: Money = Money.ZERO,
    val activeLoans: Int = 0,
    val activeBorrowers: Int = 0,
    val overdueLoans: Int = 0,
    val closedLoans: Int = 0,
    val largestActiveLoan: Pair<String, Money>? = null,
    val monthlyActivity: List<MonthlyActivity> = emptyList(),
)

class AnalyticsViewModel(
    portfolio: com.daraza.app.domain.repository.PortfolioRepository,
    today: kotlinx.coroutines.flow.Flow<LocalDate>,
) : androidx.lifecycle.ViewModel() {
    private val selected = kotlinx.coroutines.flow.MutableStateFlow(ReportingPeriod.THIS_MONTH)
    val uiState: kotlinx.coroutines.flow.StateFlow<AnalyticsUiState> =
        kotlinx.coroutines.flow.combine(portfolio.observePortfolio(today), today, selected) { view, date, period ->
            val range = period.range(date)
            val inPeriod = view.transactions.filter { it.transaction.effectiveDate in range }
            val repaymentRows = inPeriod.filter { it.transaction.type == com.daraza.app.domain.model.TransactionType.REPAYMENT_RECEIVED }
            val money = { paise: Long -> Money(paise, Money.DEFAULT_CURRENCY) }
            val totalLent = inPeriod.filter { it.transaction.type == com.daraza.app.domain.model.TransactionType.LOAN_CREATED }.sumOf { it.transaction.amount.amountInPaise }
            val totalRepayments = repaymentRows.sumOf { it.transaction.amount.amountInPaise }
            val interestCollected = repaymentRows.sumOf { it.transaction.metadata["interestPaise"]?.toLongOrNull() ?: 0L }
            val active = view.loans.filter { it.isOpen }
            val monthFormatter = DateTimeFormatter.ofPattern("MMM yyyy")
            val months = inPeriod.groupBy { YearMonth.from(it.transaction.effectiveDate) }.toSortedMap(compareByDescending { it })
                .entries.take(6).map { entry ->
                    val month = entry.key
                    val rows = entry.value
                    val lent = rows.filter { it.transaction.type == com.daraza.app.domain.model.TransactionType.LOAN_CREATED }.sumOf { it.transaction.amount.amountInPaise }
                    val repayments = rows.filter { it.transaction.type == com.daraza.app.domain.model.TransactionType.REPAYMENT_RECEIVED }.sumOf { it.transaction.amount.amountInPaise }
                    MonthlyActivity(month.atDay(1).format(monthFormatter), "Lent ${CurrencyFormatter.formatInr(lent)} · Repaid ${CurrencyFormatter.formatInr(repayments)}")
                }
            AnalyticsUiState(
                isLoading = false, period = period,
                periodDescription = "${range.start} – ${range.endInclusive}",
                totalOutstanding = view.summary.totalOutstanding,
                principalOutstanding = view.summary.principalOutstanding,
                outstandingInterest = view.summary.interestOwed,
                totalLent = money(totalLent), totalRepayments = money(totalRepayments),
                interestCollected = money(interestCollected),
                totalAccruedInterest = active.fold(0L) { sum, loan -> sum + (loan.balance?.totalInterest?.amountInPaise ?: 0L) }.let(money),
                activeLoans = active.size, activeBorrowers = view.borrowers.count { it.openLoanCount > 0 },
                overdueLoans = view.summary.overdueLoans, closedLoans = view.summary.settledLoans,
                largestActiveLoan = active.maxByOrNull { it.outstanding.amountInPaise }?.let { it.borrowerName to it.outstanding },
                monthlyActivity = months,
            )
        }.catch { emit(AnalyticsUiState(isLoading = false)) }
            .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5_000), AnalyticsUiState())
    fun selectPeriod(period: ReportingPeriod) { selected.value = period }
    companion object {
        fun factory(portfolio: com.daraza.app.domain.repository.PortfolioRepository, today: kotlinx.coroutines.flow.Flow<LocalDate>) =
            viewModelFactory {
                initializer { AnalyticsViewModel(portfolio, today) }
            }
    }
}
