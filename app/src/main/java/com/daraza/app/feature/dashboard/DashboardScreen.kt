package com.daraza.app.feature.dashboard

import android.content.res.Configuration
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.daraza.app.R
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.domain.model.ActivityItem
import com.daraza.app.domain.model.CollectionReminder
import com.daraza.app.domain.model.ReminderFeed
import com.daraza.app.domain.model.ReminderKind
import com.daraza.app.domain.model.TransactionType
import com.daraza.app.feature.common.labelRes
import com.daraza.app.ui.components.AmountText
import com.daraza.app.ui.components.DarazaBrandHeader
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.EmeraldHeroCard
import com.daraza.app.ui.components.EmptyState
import com.daraza.app.ui.components.HeaderCircleButton
import com.daraza.app.ui.components.InitialAvatar
import com.daraza.app.ui.components.PastelStatTile
import com.daraza.app.ui.components.SectionHeader
import com.daraza.app.ui.components.StatusBadgePill
import com.daraza.app.ui.components.TileTone
import com.daraza.app.ui.components.TintedCircleIcon
import com.daraza.app.ui.theme.AmountTextStyle
import com.daraza.app.ui.theme.DarazaTheme
import com.daraza.app.util.CurrencyFormatter
import com.daraza.app.util.DateFormatter
import com.daraza.app.util.Greeting
import com.daraza.app.util.formatInr
import java.time.LocalTime

/** Where the dashboard's buttons lead. */
data class DashboardActions(
    val onAddBorrower: () -> Unit,
    val onCreateLoan: () -> Unit,
    val onRecordRepayment: () -> Unit,
    val onViewLedger: () -> Unit,
    val onAskDaraza: () -> Unit,
    val onMicClick: () -> Unit,
    val onOpenAnalytics: () -> Unit = {},
    val onOpenReminders: () -> Unit = {},
    val onOpenCalendar: () -> Unit = {},
    val onOpenReminderLoan: (String) -> Unit = {},
)

@Composable
fun DashboardRoute(actions: DashboardActions) {
    val container = LocalAppContainer.current
    val viewModel: DashboardViewModel = viewModel(
        factory = DashboardViewModel.factory(
            container.portfolioRepository,
            container.todayTicker.today,
            container.settingsRepository,
        ),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    DashboardScreen(state, actions)
}

@Composable
fun DashboardScreen(state: DashboardUiState, actions: DashboardActions) {
    val greeting = remember { Greeting.forHour(LocalTime.now().hour) }
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal, vertical = Spacing.md),
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        item(key = "header") { Header(greeting.textRes, state.reminders.urgentCount, actions) }
        item(key = "hero") { HeroOutstandingCard(state) }
        item(key = "overview") { Overview(state) }
        if (state.reminders.items.isNotEmpty()) {
            item(key = "collect_alerts") {
                UpcomingRemindersCard(
                    feed = state.reminders,
                    onViewAll = actions.onOpenReminders,
                    onOpenLoan = actions.onOpenReminderLoan,
                )
            }
        }
        item(key = "actions") { QuickActions(actions) }
        item(key = "assistant") { AssistantCard(onOpen = actions.onAskDaraza, onMicClick = actions.onMicClick) }
        item(key = "recent") { RecentActivity(state.recent, actions.onViewLedger) }
    }
}

@Composable
private fun Header(greetingRes: Int, urgentCount: Int, actions: DashboardActions) {
    DarazaBrandHeader(
        title = stringResource(R.string.app_name),
        subtitle = stringResource(greetingRes),
    ) {
        HeaderCircleButton(
            icon = rememberVectorPainter(Icons.Filled.Search),
            contentDescription = stringResource(R.string.dashboard_search_cd),
            onClick = actions.onViewLedger,
        )
        HeaderCircleButton(
            icon = painterResource(R.drawable.ic_calendar),
            contentDescription = stringResource(R.string.calendar_cd),
            onClick = actions.onOpenCalendar,
        )
        HeaderCircleButton(
            icon = painterResource(R.drawable.ic_bell),
            contentDescription = stringResource(R.string.dashboard_reminders_cd),
            onClick = actions.onOpenReminders,
            badgeDot = urgentCount > 0,
        )
    }
}

@Composable
private fun HeroOutstandingCard(state: DashboardUiState) {
    val s = state.summary
    val ext = DarazaTheme.colors
    EmeraldHeroCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Spacing.xxs),
            ) {
                Text(
                    text = stringResource(R.string.total_outstanding),
                    style = MaterialTheme.typography.labelLarge,
                    color = ext.onHeroMuted,
                )
                AmountText(
                    money = s.totalOutstanding,
                    style = AmountTextStyle.Hero,
                    color = ext.onHero,
                )
                if (s.hasAnyLoans) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = pluralStringResource(R.plurals.dashboard_across_active, s.openLoans, s.openLoans),
                            style = MaterialTheme.typography.bodyMedium,
                            color = ext.onHeroMuted,
                        )
                        if (s.overdueLoans > 0) {
                            StatusBadgePill(
                                text = stringResource(R.string.dashboard_overdue_count, s.overdueLoans),
                                containerColor = ext.roseTile,
                                contentColor = ext.onRoseTile,
                            )
                        }
                    }
                } else if (!state.isLoading) {
                    Text(
                        text = stringResource(R.string.overview_empty_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = ext.onHeroMuted,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(80.dp)
                    .background(
                        Brush.radialGradient(listOf(ext.heroGlow.copy(alpha = 0.42f), Color.Transparent)),
                        CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = painterResource(R.drawable.daraza_dashboard_logo),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(62.dp),
                )
            }
        }
    }
}

@Composable
private fun Overview(state: DashboardUiState) {
    val s = state.summary
    val ext = DarazaTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        SectionHeader(stringResource(R.string.overview_title))
        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            PastelStatTile(
                label = stringResource(R.string.principal_outstanding),
                tone = TileTone.MINT,
                icon = painterResource(R.drawable.ic_coin_stack),
                modifier = Modifier.weight(1f).fillMaxHeight(),
            ) { AmountText(s.principalOutstanding, style = AmountTextStyle.Tile) }
            PastelStatTile(
                label = stringResource(R.string.repayments_received),
                tone = TileTone.TEAL,
                icon = painterResource(R.drawable.ic_arrow_down),
                modifier = Modifier.weight(1f).fillMaxHeight(),
            ) { AmountText(s.totalRepaymentsReceived, style = AmountTextStyle.Tile) }
        }
        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            PastelStatTile(
                label = stringResource(R.string.interest_accrued),
                tone = TileTone.AMBER,
                icon = painterResource(R.drawable.ic_percent),
                modifier = Modifier.weight(1f).fillMaxHeight(),
            ) { AmountText(s.interestOwed, style = AmountTextStyle.Tile, color = ext.onAmberTile) }
            PastelStatTile(
                label = stringResource(R.string.total_principal_lent),
                tone = TileTone.SURFACE,
                icon = painterResource(R.drawable.ic_receipt),
                modifier = Modifier.weight(1f).fillMaxHeight(),
            ) { AmountText(s.totalLent, style = AmountTextStyle.Tile) }
        }
        DarazaCard(modifier = Modifier.fillMaxWidth(), contentPadding = Spacing.sm) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                CompactSummaryCell(stringResource(R.string.active_loans), s.openLoans.toString(), Modifier.weight(1f))
                CompactSummaryCell(
                    stringResource(R.string.overdue_loans),
                    s.overdueLoans.toString(),
                    Modifier.weight(1f),
                    valueColor = if (s.overdueLoans > 0) ext.onRoseTile else MaterialTheme.colorScheme.onSurface,
                )
                CompactSummaryCell(stringResource(R.string.interest_collected), s.interestCollected.formatInr(), Modifier.weight(1.3f))
            }
        }
        if (state.hasError) Text(stringResource(R.string.error_load_data), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun CompactSummaryCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(value, style = AmountTextStyle.Compact, fontWeight = FontWeight.Bold, color = valueColor, maxLines = 1)
    }
}

@Composable
private fun UpcomingRemindersCard(
    feed: ReminderFeed,
    onViewAll: () -> Unit,
    onOpenLoan: (String) -> Unit,
) {
    val ext = DarazaTheme.colors
    val preview = feed.items.take(2)
    Column {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.dashboard_collect_banner_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.dashboard_collect_banner_more, feed.items.size),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clickable(onClick = onViewAll)
                    .padding(horizontal = Spacing.xs, vertical = Spacing.xxs),
            )
        }
        DarazaCard(modifier = Modifier.fillMaxWidth(), contentPadding = Spacing.sm) {
            preview.forEachIndexed { idx, item ->
                if (idx > 0) HorizontalDivider(color = ext.hairlineBorder)
                DashboardReminderRow(item) { onOpenLoan(item.loanId) }
            }
        }
    }
}

@Composable
private fun DashboardReminderRow(item: CollectionReminder, onClick: () -> Unit) {
    val ext = DarazaTheme.colors
    val (badge, bg, fg) = when (item.kind) {
        ReminderKind.OVERDUE -> Triple(stringResource(R.string.reminders_badge_overdue), ext.roseTile, ext.onRoseTile)
        ReminderKind.DUE_TODAY -> Triple(stringResource(R.string.reminders_badge_due_today), ext.amberTile, ext.onAmberTile)
        ReminderKind.COLLECT_INTEREST_TODAY -> Triple(stringResource(R.string.reminders_badge_collect_today), ext.mintTile, ext.onMintTile)
        ReminderKind.DUE_SOON -> Triple(stringResource(R.string.reminders_badge_due_soon), ext.amberTile, ext.onAmberTile)
        ReminderKind.UPCOMING_COLLECT_DAY -> Triple(stringResource(R.string.reminders_badge_upcoming), ext.tealTile, ext.onTealTile)
    }
    val note = when (item.kind) {
        ReminderKind.OVERDUE -> pluralStringResource(R.plurals.reminders_desc_overdue_days, item.daysDelta, item.daysDelta)
        ReminderKind.DUE_TODAY -> stringResource(R.string.reminders_desc_due_today)
        ReminderKind.COLLECT_INTEREST_TODAY -> stringResource(R.string.reminders_desc_collect_today, CurrencyFormatter.formatInr(item.accruedInterest.amountInPaise))
        ReminderKind.DUE_SOON -> pluralStringResource(R.plurals.reminders_desc_due_in, item.daysDelta, item.daysDelta, DateFormatter.format(item.triggerDate))
        ReminderKind.UPCOMING_COLLECT_DAY -> pluralStringResource(R.plurals.reminders_desc_collect_in, item.daysDelta, item.daysDelta, DateFormatter.format(item.triggerDate))
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = Spacing.xs, horizontal = Spacing.xxs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        InitialAvatar(item.borrowerName, size = 38.dp)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Text(item.borrowerName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                StatusBadgePill(badge, bg, fg)
            }
            Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        AmountText(item.outstanding, style = AmountTextStyle.Compact)
    }
}

@Composable
private fun QuickActions(a: DashboardActions) {
    val ext = DarazaTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        SectionHeader(stringResource(R.string.quick_actions_title))
        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            CompactQuickButton(
                icon = rememberVectorPainter(Icons.Filled.Add),
                label = stringResource(R.string.action_create_loan),
                onClick = a.onCreateLoan,
                iconBg = MaterialTheme.colorScheme.primary,
                iconTint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            CompactQuickButton(
                icon = painterResource(R.drawable.ic_arrow_down),
                label = stringResource(R.string.action_record_repayment),
                onClick = a.onRecordRepayment,
                iconBg = ext.tealTile,
                iconTint = ext.onTealTile,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
        }
        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            CompactQuickButton(
                icon = rememberVectorPainter(Icons.Filled.Person),
                label = stringResource(R.string.action_add_borrower),
                onClick = a.onAddBorrower,
                iconBg = ext.mintTile,
                iconTint = ext.onMintTile,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            CompactQuickButton(
                icon = painterResource(R.drawable.ic_nav_ledger),
                label = stringResource(R.string.action_view_ledger),
                onClick = a.onViewLedger,
                iconBg = ext.amberTile,
                iconTint = ext.onAmberTile,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
        }
    }
}

@Composable
private fun CompactQuickButton(
    icon: Painter,
    label: String,
    onClick: () -> Unit,
    iconBg: Color,
    iconTint: Color,
    modifier: Modifier = Modifier,
) {
    DarazaCard(onClick = onClick, modifier = modifier.defaultMinSize(minHeight = 64.dp), contentPadding = Spacing.sm) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Box(
                modifier = Modifier.size(34.dp).background(iconBg, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painter = icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(18.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun AssistantCard(onOpen: () -> Unit, onMicClick: () -> Unit) {
    val ext = DarazaTheme.colors
    DarazaCard(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth(),
        containerColor = ext.mintTile,
        border = null,
        contentPadding = Spacing.sm,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            TintedCircleIcon(
                icon = painterResource(R.drawable.ic_sparkles),
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                size = 38.dp,
                iconSize = 18.dp,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.dashboard_assistant_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                Text(stringResource(R.string.dashboard_assistant_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Surface(
                onClick = onMicClick,
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(Size.minTouchTarget),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_mic),
                    contentDescription = stringResource(R.string.dashboard_mic_cd),
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
    }
}

@Composable
private fun RecentActivity(items: List<ActivityItem>, onSeeAll: () -> Unit) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.recent_activity_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (items.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.dashboard_see_all),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clickable(onClick = onSeeAll)
                        .padding(horizontal = Spacing.xs, vertical = Spacing.xxs),
                )
            }
        }
        DarazaCard(modifier = Modifier.fillMaxWidth(), contentPadding = Spacing.sm) {
            if (items.isEmpty()) {
                EmptyState(
                    icon = painterResource(R.drawable.ic_nav_ledger),
                    title = stringResource(R.string.recent_activity_empty_title),
                    message = stringResource(R.string.recent_activity_empty_body),
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                items.forEachIndexed { i, item ->
                    if (i > 0) HorizontalDivider(color = DarazaTheme.colors.hairlineBorder)
                    ActivityRow(item)
                }
            }
        }
    }
}

@Composable
private fun ActivityRow(item: ActivityItem) {
    val t = item.transaction
    val ext = DarazaTheme.colors
    val (iconRes, bg, fg) = when (t.type) {
        TransactionType.REPAYMENT_RECEIVED, TransactionType.LOAN_SETTLED ->
            Triple(R.drawable.ic_arrow_down, ext.mintTile, ext.onMintTile)
        TransactionType.LOAN_CREATED ->
            Triple(R.drawable.ic_arrow_up_right, ext.amberTile, ext.onAmberTile)
        else ->
            Triple(R.drawable.ic_percent, ext.tealTile, ext.onTealTile)
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.xs, horizontal = Spacing.xxs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        TintedCircleIcon(
            icon = painterResource(iconRes),
            containerColor = bg,
            contentColor = fg,
            size = 38.dp,
            iconSize = 18.dp,
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(t.type.labelRes()), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            Text(
                stringResource(R.string.activity_line, item.borrowerName, DateFormatter.format(t.effectiveDate)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (t.type != TransactionType.LOAN_SETTLED && t.type != TransactionType.INTEREST_RATE_CHANGED) {
            val isInflow = t.type == TransactionType.REPAYMENT_RECEIVED
            val prefix = if (isInflow) "+" else "-"
            val color = if (isInflow) ext.incomeText else ext.expenseText
            Text(
                text = "$prefix${t.amount.formatInr()}",
                style = AmountTextStyle.Compact,
                fontWeight = FontWeight.SemiBold,
                color = color,
            )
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
