package com.daraza.app.feature.analytics

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.daraza.app.R
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.designsystem.Size as AppSize
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.domain.model.AppLanguage
import com.daraza.app.domain.model.BorrowerSummary
import com.daraza.app.domain.model.LoanSummary
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.TransactionType
import com.daraza.app.feature.borrower.BorrowerStatusChip
import com.daraza.app.feature.borrower.status
import com.daraza.app.feature.common.labelRes
import com.daraza.app.ui.components.AmountText
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.EmptyState
import com.daraza.app.ui.components.HeaderCircleButton
import com.daraza.app.ui.components.InitialAvatar
import com.daraza.app.ui.components.LoadingView
import com.daraza.app.ui.components.PastelStatTile
import com.daraza.app.ui.components.PillSegmentedTabs
import com.daraza.app.ui.components.SectionHeader
import com.daraza.app.ui.components.StatusBadgePill
import com.daraza.app.ui.components.StatusChip
import com.daraza.app.ui.components.TileTone
import com.daraza.app.ui.theme.AmountTextStyle
import com.daraza.app.ui.theme.DarazaTheme
import com.daraza.app.util.CurrencyFormatter
import com.daraza.app.util.DateFormatter
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlin.math.max
import kotlin.math.roundToInt

private enum class AnalyticsTab(val labelRes: Int) {
    OVERVIEW(R.string.analytics_tab_overview),
    LOANS(R.string.analytics_tab_loans),
    BORROWERS(R.string.analytics_tab_borrowers),
}

@Composable
fun AnalyticsRoute(onOpenExport: () -> Unit = {}) {
    val container = LocalAppContainer.current
    val vm: AnalyticsViewModel = viewModel(
        factory = AnalyticsViewModel.factory(
            container.portfolioRepository,
            container.todayTicker.today,
            container.settingsRepository.appLanguage,
        ),
    )
    val state by vm.uiState.collectAsStateWithLifecycle()
    AnalyticsScreen(state, vm::selectPeriod, onOpenExport)
}

@Composable
fun AnalyticsScreen(
    state: AnalyticsUiState,
    onPeriodSelected: (ReportingPeriod) -> Unit,
    onOpenExport: () -> Unit = {},
) {
    if (state.isLoading) {
        LoadingView()
        return
    }
    var selectedTab by remember { mutableStateOf(AnalyticsTab.OVERVIEW) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal, vertical = Spacing.md),
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        item(key = "header") { AnalyticsHeader(state, onPeriodSelected, onOpenExport) }
        item(key = "tabs") {
            PillSegmentedTabs(
                options = AnalyticsTab.entries,
                selected = selectedTab,
                label = { stringResource(it.labelRes) },
                onSelected = { selectedTab = it },
            )
        }
        when (selectedTab) {
            AnalyticsTab.OVERVIEW -> {
                item(key = "movement") { MoneyMovementGrid(state) }
                item(key = "trend") { RepaymentTrendChartCard(state) }
                item(key = "ratio_row") { RateAndBorrowersRow(state) }
                item(key = "distribution") { LoanDistributionCard(state) }
                item(key = "portfolio") { PortfolioSection(state) }
                item(key = "largest") { LargestLoanAndBasis(state) }
            }
            AnalyticsTab.LOANS -> {
                if (state.activeLoansList.isEmpty()) {
                    item(key = "no_loans") {
                        DarazaCard(modifier = Modifier.fillMaxWidth()) {
                            EmptyState(
                                icon = painterResource(R.drawable.ic_receipt),
                                title = stringResource(R.string.analytics_no_loans_period),
                                message = stringResource(R.string.analytics_empty_body),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                } else {
                    items(items = state.activeLoansList, key = { it.loan.id }) { loan ->
                        AnalyticsLoanCard(loan)
                    }
                }
            }
            AnalyticsTab.BORROWERS -> {
                if (state.borrowersList.isEmpty()) {
                    item(key = "no_borrowers") {
                        DarazaCard(modifier = Modifier.fillMaxWidth()) {
                            EmptyState(
                                icon = painterResource(R.drawable.ic_nav_ledger),
                                title = stringResource(R.string.analytics_no_borrowers_period),
                                message = stringResource(R.string.analytics_empty_body),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                } else {
                    items(items = state.borrowersList, key = { it.borrower.id }) { borrower ->
                        AnalyticsBorrowerCard(borrower)
                    }
                }
            }
        }
    }
}

@Composable
private fun AnalyticsHeader(
    state: AnalyticsUiState,
    onPeriodSelected: (ReportingPeriod) -> Unit,
    onOpenExport: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val allTimeText = stringResource(R.string.analytics_period_all_time)
    val desc = if (state.period == ReportingPeriod.ALL_TIME) allTimeText else state.periodDescription

    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.analytics_title), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            HeaderCircleButton(
                icon = painterResource(R.drawable.ic_download),
                contentDescription = stringResource(R.string.analytics_export_cd),
                onClick = onOpenExport,
            )
            Box {
                Surface(
                    onClick = { menuExpanded = true },
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, DarazaTheme.colors.hairlineBorder),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xxs),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_calendar),
                            contentDescription = stringResource(R.string.analytics_period_select_cd),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = stringResource(state.period.labelRes),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                        )
                        Icon(
                            imageVector = Icons.Filled.KeyboardArrowDown,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                    ReportingPeriod.entries.forEach { period ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    stringResource(period.labelRes),
                                    fontWeight = if (period == state.period) FontWeight.Bold else FontWeight.Normal,
                                    color = if (period == state.period) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onPeriodSelected(period)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MoneyMovementGrid(state: AnalyticsUiState) {
    val ext = DarazaTheme.colors
    val lentCaption = state.lentDeltaPercent?.let { pct ->
        val signed = if (pct >= 0) "+$pct%" else "$pct%"
        stringResource(R.string.analytics_trend_vs_prev, signed)
    }
    val repaidCaption = state.repaidDeltaPercent?.let { pct ->
        val signed = if (pct >= 0) "+$pct%" else "$pct%"
        stringResource(R.string.analytics_trend_vs_prev, signed)
    }
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            PastelStatTile(
                label = stringResource(R.string.total_principal_lent),
                tone = TileTone.MINT,
                icon = painterResource(R.drawable.ic_coin_stack),
                caption = lentCaption,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            ) { AmountText(state.totalLent, style = AmountTextStyle.Tile) }
            PastelStatTile(
                label = stringResource(R.string.total_repayments),
                tone = TileTone.TEAL,
                icon = painterResource(R.drawable.ic_arrow_down),
                caption = repaidCaption,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            ) { AmountText(state.totalRepayments, style = AmountTextStyle.Tile) }
        }
        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            PastelStatTile(
                label = stringResource(R.string.total_outstanding),
                tone = TileTone.AMBER,
                icon = painterResource(R.drawable.ic_receipt),
                modifier = Modifier.weight(1f).fillMaxHeight(),
            ) { AmountText(state.totalOutstanding, style = AmountTextStyle.Tile, color = ext.onAmberTile) }
            PastelStatTile(
                label = stringResource(R.string.interest_collected),
                tone = TileTone.MINT,
                icon = painterResource(R.drawable.ic_percent),
                modifier = Modifier.weight(1f).fillMaxHeight(),
            ) { AmountText(state.interestCollected, style = AmountTextStyle.Tile) }
        }
    }
}

@Composable
private fun RepaymentTrendChartCard(state: AnalyticsUiState) {
    val ext = DarazaTheme.colors
    val chartMonths = remember(state.monthlyActivity) { state.monthlyActivity.reversed() }
    DarazaCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(stringResource(R.string.analytics_repayment_trend), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
                LegendDot(ext.chartLightBar, stringResource(R.string.analytics_legend_lent))
                LegendDot(ext.chartDarkBar, stringResource(R.string.analytics_legend_repaid))
            }
        }
        Spacer(Modifier.height(Spacing.sm))
        if (chartMonths.isEmpty()) {
            EmptyState(
                icon = painterResource(R.drawable.ic_nav_analytics),
                title = stringResource(R.string.analytics_empty_title),
                message = stringResource(R.string.analytics_empty_body),
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            val maxPaise = max(1L, chartMonths.maxOf { max(it.lentPaise, it.repaidPaise) })
            val gridColor = ext.hairlineBorder
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(140.dp)
                    .padding(top = Spacing.xs),
            ) {
                val h = size.height
                val w = size.width
                for (i in 0..2) {
                    val y = h * (1f - i / 2f)
                    drawLine(gridColor, start = Offset(0f, y), end = Offset(w, y), strokeWidth = 1.dp.toPx())
                }
                val slotWidth = w / chartMonths.size.toFloat()
                val barWidth = (slotWidth * 0.24f).coerceIn(10.dp.toPx(), 20.dp.toPx())
                val gap = (barWidth * 0.35f).coerceAtLeast(3.dp.toPx())
                chartMonths.forEachIndexed { idx, month ->
                    val center = slotWidth * idx + slotWidth / 2f
                    val lentH = (month.lentPaise.toFloat() / maxPaise) * (h - 8.dp.toPx())
                    val repaidH = (month.repaidPaise.toFloat() / maxPaise) * (h - 8.dp.toPx())
                    if (lentH > 0f) {
                        drawRoundRect(
                            color = ext.chartLightBar,
                            topLeft = Offset(center - gap / 2f - barWidth, h - lentH),
                            size = Size(barWidth, lentH.coerceAtLeast(4.dp.toPx())),
                            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                        )
                    }
                    if (repaidH > 0f) {
                        drawRoundRect(
                            color = ext.chartDarkBar,
                            topLeft = Offset(center + gap / 2f, h - repaidH),
                            size = Size(barWidth, repaidH.coerceAtLeast(4.dp.toPx())),
                            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                        )
                    }
                }
            }
            Row(modifier = Modifier.fillMaxWidth().padding(top = Spacing.xxs)) {
                chartMonths.forEach { month ->
                    Text(
                        text = month.shortLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = Spacing.sm), color = ext.hairlineBorder)
            state.monthlyActivity.forEach { month ->
                Column(modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.xxs)) {
                    Text(month.month, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        stringResource(R.string.analytics_month_summary, month.lentFormatted, month.repaidFormatted),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun RateAndBorrowersRow(state: AnalyticsUiState) {
    val ext = DarazaTheme.colors
    val lent = state.totalLentAllTimePaise
    val repaid = state.totalRepaidAllTimePaise
    val rateFraction = if (lent > 0L) (repaid.toFloat() / lent.toFloat()).coerceIn(0f, 1f) else 0f
    val ratePercent = (rateFraction * 100f).roundToInt()

    Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        DarazaCard(modifier = Modifier.weight(1f).fillMaxHeight(), contentPadding = Spacing.sm) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                Text(stringResource(R.string.analytics_repayment_rate), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Box(modifier = Modifier.size(84.dp), contentAlignment = Alignment.Center) {
                    val trackColor = ext.mintTile
                    val ringColor = MaterialTheme.colorScheme.primary
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val stroke = 9.dp.toPx()
                        drawArc(
                            color = trackColor,
                            startAngle = -90f,
                            sweepAngle = 360f,
                            useCenter = false,
                            style = Stroke(width = stroke, cap = StrokeCap.Round),
                        )
                        if (rateFraction > 0f) {
                            drawArc(
                                color = ringColor,
                                startAngle = -90f,
                                sweepAngle = 360f * rateFraction,
                                useCenter = false,
                                style = Stroke(width = stroke, cap = StrokeCap.Round),
                            )
                        }
                    }
                    Text("$ratePercent%", style = AmountTextStyle.Standard, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                }
                Text(
                    stringResource(R.string.analytics_of_total_lent),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        DarazaCard(modifier = Modifier.weight(1f).fillMaxHeight(), contentPadding = Spacing.sm) {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Text(stringResource(R.string.analytics_total_borrowers), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(state.borrowersList.size.toString(), style = AmountTextStyle.Hero, color = MaterialTheme.colorScheme.onSurface)
                Text(
                    stringResource(R.string.analytics_borrowers_active_sub, state.activeBorrowers, state.closedLoans),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state.overdueLoans > 0) {
                    StatusBadgePill(
                        text = stringResource(R.string.dashboard_overdue_count, state.overdueLoans),
                        containerColor = ext.roseTile,
                        contentColor = ext.onRoseTile,
                    )
                }
            }
        }
    }
}

@Composable
private fun LoanDistributionCard(state: AnalyticsUiState) {
    val ext = DarazaTheme.colors
    val repaid = state.totalRepaidAllTimePaise.coerceAtLeast(0L)
    val outstanding = state.totalOutstanding.amountInPaise.coerceAtLeast(0L)
    val total = max(1L, repaid + outstanding)
    val repaidWeight = (repaid.toFloat() / total.toFloat()).coerceIn(0f, 1f)

    DarazaCard(modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.analytics_loan_distribution), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(Spacing.sm))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(12.dp)
                .clip(RoundedCornerShape(50))
                .background(ext.chartLightBar),
        ) {
            if (repaidWeight > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(repaidWeight)
                        .fillMaxHeight()
                        .background(ext.chartDarkBar),
                )
            }
        }
        Spacer(Modifier.height(Spacing.sm))
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            LegendDot(ext.chartDarkBar, stringResource(R.string.analytics_legend_repaid), modifier = Modifier.weight(1f))
            Text(CurrencyFormatter.formatInr(repaid), style = AmountTextStyle.Compact)
        }
        Spacer(Modifier.height(Spacing.xxs))
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            LegendDot(ext.chartLightBar, stringResource(R.string.analytics_legend_outstanding), modifier = Modifier.weight(1f))
            AmountText(state.totalOutstanding, style = AmountTextStyle.Compact)
        }
    }
}

@Composable
private fun PortfolioSection(state: AnalyticsUiState) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        SectionHeader(stringResource(R.string.analytics_portfolio_overview))
        DarazaCard(modifier = Modifier.fillMaxWidth()) {
            MetricRow(stringResource(R.string.principal_outstanding), state.principalOutstanding)
            HorizontalDivider(color = DarazaTheme.colors.hairlineBorder)
            MetricRow(stringResource(R.string.outstanding_interest), state.outstandingInterest)
            HorizontalDivider(color = DarazaTheme.colors.hairlineBorder)
            MetricRow(stringResource(R.string.total_accrued_interest), state.totalAccruedInterest)
            Text(
                stringResource(R.string.analytics_balance_period_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = Spacing.xs),
            )
            Text(
                stringResource(R.string.analytics_interest_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = Spacing.xxs),
            )
        }
    }
}

@Composable
private fun LargestLoanAndBasis(state: AnalyticsUiState) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            PastelStatTile(stringResource(R.string.active_loans), Modifier.weight(1f).fillMaxHeight(), TileTone.SURFACE) {
                Text(state.activeLoans.toString(), style = AmountTextStyle.Standard)
            }
            PastelStatTile(stringResource(R.string.analytics_closed_loans), Modifier.weight(1f).fillMaxHeight(), TileTone.TEAL) {
                Text(state.closedLoans.toString(), style = AmountTextStyle.Standard)
            }
        }
        state.largestActiveLoan?.let { (name, amount) ->
            DarazaCard(modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.analytics_largest_active_loan), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(modifier = Modifier.fillMaxWidth().padding(top = Spacing.xxs), verticalAlignment = Alignment.CenterVertically) {
                    Text(name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    AmountText(amount, style = AmountTextStyle.Standard)
                }
            }
        }
        Text(stringResource(R.string.analytics_rankings_basis), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AnalyticsLoanCard(loan: LoanSummary) {
    DarazaCard(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            InitialAvatar(loan.borrowerName, size = 40.dp)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                ) {
                    Text(
                        loan.borrowerName,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    AmountText(loan.outstanding, style = AmountTextStyle.Compact)
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusChip(loan.status)
                    Text(stringResource(loan.loan.loanType.labelRes()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun AnalyticsBorrowerCard(b: BorrowerSummary) {
    DarazaCard(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            InitialAvatar(b.borrower.name, size = 40.dp)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                ) {
                    Text(
                        b.borrower.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    AmountText(b.totalOutstanding, style = AmountTextStyle.Compact)
                }
                BorrowerStatusChip(b.status())
            }
        }
    }
}

@Composable
private fun LegendDot(color: Color, label: String, modifier: Modifier = Modifier) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
        Box(modifier = Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(color))
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun MetricRow(label: String, value: Money) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = AppSize.minTouchTarget),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        AmountText(value, style = AmountTextStyle.Compact)
    }
}

enum class ReportingPeriod(val labelRes: Int) {
    TODAY(R.string.analytics_period_today),
    THIS_WEEK(R.string.analytics_period_this_week),
    THIS_MONTH(R.string.analytics_period_this_month),
    LAST_MONTH(R.string.analytics_period_last_month),
    LAST_3_MONTHS(R.string.analytics_period_last_3_months),
    LAST_6_MONTHS(R.string.analytics_period_last_6_months),
    THIS_YEAR(R.string.analytics_period_this_year),
    PREVIOUS_YEAR(R.string.analytics_period_previous_year),
    ALL_TIME(R.string.analytics_period_all_time),
    ;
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

    fun previousRange(today: LocalDate): ClosedRange<LocalDate>? = when (this) {
        TODAY -> today.minusDays(1)..today.minusDays(1)
        THIS_WEEK -> {
            val start = today.minusDays((today.dayOfWeek.value - 1).toLong())
            start.minusWeeks(1)..start.minusDays(1)
        }
        THIS_MONTH -> {
            val prevMonth = today.withDayOfMonth(1).minusMonths(1)
            prevMonth..today.withDayOfMonth(1).minusDays(1)
        }
        LAST_MONTH -> {
            val prev2 = today.withDayOfMonth(1).minusMonths(2)
            prev2..today.withDayOfMonth(1).minusMonths(1).minusDays(1)
        }
        LAST_3_MONTHS -> {
            val start = today.withDayOfMonth(1).minusMonths(2)
            start.minusMonths(3)..start.minusDays(1)
        }
        LAST_6_MONTHS -> {
            val start = today.withDayOfMonth(1).minusMonths(5)
            start.minusMonths(6)..start.minusDays(1)
        }
        THIS_YEAR -> {
            val start = today.withDayOfYear(1)
            start.minusYears(1)..start.minusDays(1)
        }
        PREVIOUS_YEAR -> {
            val start = today.withDayOfYear(1).minusYears(1)
            start.minusYears(1)..start.minusDays(1)
        }
        ALL_TIME -> null
    }
}

data class MonthlyActivity(
    val month: String,
    val lentFormatted: String,
    val repaidFormatted: String,
    val lentPaise: Long = 0L,
    val repaidPaise: Long = 0L,
    val shortLabel: String = month,
)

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
    val lentDeltaPercent: Int? = null,
    val repaidDeltaPercent: Int? = null,
    val totalLentAllTimePaise: Long = 0L,
    val totalRepaidAllTimePaise: Long = 0L,
    val activeLoans: Int = 0,
    val activeBorrowers: Int = 0,
    val overdueLoans: Int = 0,
    val closedLoans: Int = 0,
    val largestActiveLoan: Pair<String, Money>? = null,
    val monthlyActivity: List<MonthlyActivity> = emptyList(),
    val activeLoansList: List<LoanSummary> = emptyList(),
    val borrowersList: List<BorrowerSummary> = emptyList(),
)

class AnalyticsViewModel(
    portfolio: com.daraza.app.domain.repository.PortfolioRepository,
    today: kotlinx.coroutines.flow.Flow<LocalDate>,
    appLanguage: kotlinx.coroutines.flow.Flow<AppLanguage> = flowOf(AppLanguage.Default),
) : androidx.lifecycle.ViewModel() {
    private val selected = kotlinx.coroutines.flow.MutableStateFlow(ReportingPeriod.THIS_MONTH)
    val uiState: kotlinx.coroutines.flow.StateFlow<AnalyticsUiState> =
        kotlinx.coroutines.flow.combine(portfolio.observePortfolio(today), today, selected, appLanguage) { view, date, period, lang ->
            val hi = lang == AppLanguage.HINDI
            val range = period.range(date)
            val inPeriod = view.transactions.filter { it.transaction.effectiveDate in range }
            val repaymentRows = inPeriod.filter { it.transaction.type == TransactionType.REPAYMENT_RECEIVED }
            val money = { paise: Long -> Money(paise, Money.DEFAULT_CURRENCY) }
            val totalLent = inPeriod.filter { it.transaction.type == TransactionType.LOAN_CREATED }.sumOf { it.transaction.amount.amountInPaise }
            val totalRepayments = repaymentRows.sumOf { it.transaction.amount.amountInPaise }
            val interestCollected = repaymentRows.sumOf { it.transaction.metadata["interestPaise"]?.toLongOrNull() ?: 0L }
            val prevRange = period.previousRange(date)
            val prevTransactions = if (prevRange != null) view.transactions.filter { it.transaction.effectiveDate in prevRange } else emptyList()
            val prevLent = prevTransactions.filter { it.transaction.type == TransactionType.LOAN_CREATED }.sumOf { it.transaction.amount.amountInPaise }
            val prevRepaid = prevTransactions.filter { it.transaction.type == TransactionType.REPAYMENT_RECEIVED }.sumOf { it.transaction.amount.amountInPaise }
            fun pctDelta(cur: Long, prev: Long): Int? = if (prev > 0L) (((cur - prev) * 100.0) / prev).roundToInt() else null
            val active = view.loans.filter { it.isOpen }.sortedByDescending { it.outstanding.amountInPaise }
            val months = inPeriod.groupBy { YearMonth.from(it.transaction.effectiveDate) }.toSortedMap(compareByDescending { it })
                .entries.take(6).map { entry ->
                    val month = entry.key
                    val rows = entry.value
                    val lent = rows.filter { it.transaction.type == TransactionType.LOAN_CREATED }.sumOf { it.transaction.amount.amountInPaise }
                    val repayments = rows.filter { it.transaction.type == TransactionType.REPAYMENT_RECEIVED }.sumOf { it.transaction.amount.amountInPaise }
                    val fullLabel = DateFormatter.formatMonthYear(month, hi)
                    val short = fullLabel.substringBefore(' ').take(4)
                    MonthlyActivity(
                        month = fullLabel,
                        lentFormatted = CurrencyFormatter.formatInr(lent),
                        repaidFormatted = CurrencyFormatter.formatInr(repayments),
                        lentPaise = lent,
                        repaidPaise = repayments,
                        shortLabel = short,
                    )
                }
            AnalyticsUiState(
                isLoading = false,
                period = period,
                periodDescription = "${DateFormatter.format(range.start, hi)} – ${DateFormatter.format(range.endInclusive, hi)}",
                totalOutstanding = view.summary.totalOutstanding,
                principalOutstanding = view.summary.principalOutstanding,
                outstandingInterest = view.summary.interestOwed,
                totalLent = money(totalLent),
                totalRepayments = money(totalRepayments),
                interestCollected = money(interestCollected),
                totalAccruedInterest = active.fold(0L) { sum, loan -> sum + (loan.balance?.totalInterest?.amountInPaise ?: 0L) }.let(money),
                lentDeltaPercent = pctDelta(totalLent, prevLent),
                repaidDeltaPercent = pctDelta(totalRepayments, prevRepaid),
                totalLentAllTimePaise = view.summary.totalLent.amountInPaise,
                totalRepaidAllTimePaise = view.summary.totalRepaymentsReceived.amountInPaise,
                activeLoans = active.size,
                activeBorrowers = view.borrowers.count { it.openLoanCount > 0 },
                overdueLoans = view.summary.overdueLoans,
                closedLoans = view.summary.settledLoans,
                largestActiveLoan = active.firstOrNull()?.let { it.borrowerName to it.outstanding },
                monthlyActivity = months,
                activeLoansList = active,
                borrowersList = view.borrowers.sortedByDescending { it.totalOutstanding.amountInPaise },
            )
        }.catch { emit(AnalyticsUiState(isLoading = false)) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AnalyticsUiState())

    fun selectPeriod(period: ReportingPeriod) { selected.value = period }

    companion object {
        fun factory(
            portfolio: com.daraza.app.domain.repository.PortfolioRepository,
            today: kotlinx.coroutines.flow.Flow<LocalDate>,
            appLanguage: kotlinx.coroutines.flow.Flow<AppLanguage> = flowOf(AppLanguage.Default),
        ) =
            viewModelFactory {
                initializer { AnalyticsViewModel(portfolio, today, appLanguage) }
            }
    }
}
