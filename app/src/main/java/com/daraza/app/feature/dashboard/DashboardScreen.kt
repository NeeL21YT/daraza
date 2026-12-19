package com.daraza.app.feature.dashboard

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.HorizontalDivider
import androidx.compose.foundation.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.daraza.app.R
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.domain.model.ActivityItem
import com.daraza.app.domain.model.PortfolioSummary
import com.daraza.app.domain.model.TransactionType
import com.daraza.app.feature.common.labelRes
import com.daraza.app.ui.components.ActionTile
import com.daraza.app.ui.components.AmountText
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.EmptyState
import com.daraza.app.ui.components.SectionHeader
import com.daraza.app.ui.components.StatTile
import com.daraza.app.ui.theme.AmountTextStyle
import com.daraza.app.ui.theme.DarazaTheme
import com.daraza.app.util.DateFormatter
import com.daraza.app.util.Greeting
import java.time.LocalTime

/** Where the dashboard's buttons lead. */
data class DashboardActions(
    val onAddBorrower: () -> Unit,
    val onCreateLoan: () -> Unit,
    val onRecordRepayment: () -> Unit,
    val onViewLedger: () -> Unit,
    val onAskDaraza: () -> Unit,
    val onMicClick: () -> Unit,
)

@Composable
fun DashboardRoute(actions: DashboardActions) {
    val container = LocalAppContainer.current
    val viewModel: DashboardViewModel = viewModel(factory = DashboardViewModel.factory(container.portfolioRepository, container.todayTicker.today))
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    DashboardScreen(state, actions)
}

@Composable
fun DashboardScreen(state: DashboardUiState, actions: DashboardActions) {
    val greeting = remember { Greeting.forHour(LocalTime.now().hour) }
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal, vertical = Spacing.md),
        verticalArrangement = Arrangement.spacedBy(Spacing.lg),
    ) {
        item(key = "header") { Header(greeting.textRes) }
        item(key = "assistant") { AssistantCard(onOpen = actions.onAskDaraza, onMicClick = actions.onMicClick) }
        item(key = "overview") { Overview(state) }
        item(key = "actions") { QuickActions(actions) }
        item(key = "recent") { RecentActivity(state.recent) }
    }
}

@Composable
private fun Header(greetingRes: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md), verticalAlignment = Alignment.Top) {
        Image(
            painter = painterResource(R.drawable.daraza_logo),
            contentDescription = stringResource(R.string.app_name),
            modifier = Modifier.size(64.dp).clip(RoundedCornerShape(16.dp)),
        )
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
            Text(stringResource(greetingRes), style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.semantics { heading() })
            Text(stringResource(R.string.dashboard_intro), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun AssistantCard(onOpen: () -> Unit, onMicClick: () -> Unit) {
    DarazaCard(onClick = onOpen, modifier = Modifier.fillMaxWidth(), containerColor = MaterialTheme.colorScheme.primary, border = null, contentPadding = Spacing.lg) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Text(stringResource(R.string.dashboard_assistant_title), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onPrimary)
                Text(stringResource(R.string.dashboard_assistant_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimary)
                Text(stringResource(R.string.dashboard_assistant_note), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimary)
            }
            Surface(
                onClick = onMicClick, shape = CircleShape, color = MaterialTheme.colorScheme.onPrimary,
                contentColor = MaterialTheme.colorScheme.primary, modifier = Modifier.size(Size.fab),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_mic), contentDescription = stringResource(R.string.dashboard_mic_cd),
                    modifier = Modifier.size(Size.fab).padding(14.dp),
                )
            }
        }
    }
}

@Composable
private fun Overview(state: DashboardUiState) {
    val s = state.summary
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        SectionHeader(stringResource(R.string.overview_title))
        DarazaCard(modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.total_outstanding), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            AmountText(money = s.totalOutstanding, style = AmountTextStyle.Hero)
        }
        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            StatTile(stringResource(R.string.principal_outstanding), Modifier.weight(1f).fillMaxHeight()) { AmountText(s.principalOutstanding) }
            StatTile(stringResource(R.string.interest_accrued), Modifier.weight(1f).fillMaxHeight()) { AmountText(s.interestOwed) }
        }
        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            StatTile(stringResource(R.string.active_loans), Modifier.weight(1f).fillMaxHeight()) {
                Text(s.openLoans.toString(), style = AmountTextStyle.Standard, color = MaterialTheme.colorScheme.onSurface)
            }
            StatTile(stringResource(R.string.overdue_loans), Modifier.weight(1f).fillMaxHeight()) {
                Text(
                    s.overdueLoans.toString(), style = AmountTextStyle.Standard,
                    color = if (s.overdueLoans > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        StatTile(stringResource(R.string.repayments_received), Modifier.fillMaxWidth()) { AmountText(s.totalRepaymentsReceived) }
        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            StatTile(stringResource(R.string.total_principal_lent), Modifier.weight(1f).fillMaxHeight()) { AmountText(s.totalLent) }
            StatTile(stringResource(R.string.interest_collected), Modifier.weight(1f).fillMaxHeight()) { AmountText(s.interestCollected) }
        }
        if (!state.isLoading && !s.hasAnyLoans) {
            Text(stringResource(R.string.overview_empty_note), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (state.hasError) Text(stringResource(R.string.error_load_data), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun QuickActions(a: DashboardActions) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        SectionHeader(stringResource(R.string.quick_actions_title))
        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            ActionTile(rememberVectorPainter(Icons.Filled.Person), stringResource(R.string.action_add_borrower), a.onAddBorrower, Modifier.weight(1f).fillMaxHeight())
            ActionTile(rememberVectorPainter(Icons.Filled.Add), stringResource(R.string.action_create_loan), a.onCreateLoan, Modifier.weight(1f).fillMaxHeight())
        }
        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            ActionTile(rememberVectorPainter(Icons.Filled.Check), stringResource(R.string.action_record_repayment), a.onRecordRepayment, Modifier.weight(1f).fillMaxHeight())
            ActionTile(painterResource(R.drawable.ic_nav_ledger), stringResource(R.string.action_view_ledger), a.onViewLedger, Modifier.weight(1f).fillMaxHeight())
        }
    }
}

@Composable
private fun RecentActivity(items: List<ActivityItem>) {
    Column {
        SectionHeader(stringResource(R.string.recent_activity_title))
        DarazaCard(modifier = Modifier.fillMaxWidth()) {
            if (items.isEmpty()) {
                EmptyState(
                    icon = painterResource(R.drawable.ic_nav_ledger), title = stringResource(R.string.recent_activity_empty_title),
                    message = stringResource(R.string.recent_activity_empty_body), modifier = Modifier.fillMaxWidth(),
                )
            } else {
                items.forEachIndexed { i, item ->
                    if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ActivityRow(item)
                }
            }
        }
    }
}

@Composable
private fun ActivityRow(item: ActivityItem) {
    val t = item.transaction
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(stringResource(t.type.labelRes()), style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(R.string.activity_line, item.borrowerName, DateFormatter.format(t.effectiveDate)),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (t.type != TransactionType.LOAN_SETTLED && t.type != TransactionType.INTEREST_RATE_CHANGED) {
            AmountText(t.amount, style = AmountTextStyle.Compact)
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun DashboardPreviewLight() {
    DarazaTheme(darkTheme = false) { DashboardScreen(DashboardUiState(isLoading = false), DashboardActions({}, {}, {}, {}, {}, {})) }
}

@Preview(showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun DashboardPreviewDark() {
    DarazaTheme(darkTheme = true) { DashboardScreen(DashboardUiState(isLoading = false), DashboardActions({}, {}, {}, {}, {}, {})) }
}
