package com.daraza.app.feature.notifications

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.daraza.app.R
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.core.designsystem.Size
import com.daraza.app.core.designsystem.Spacing
import com.daraza.app.domain.finance.CollectionScheduleCalculator
import com.daraza.app.domain.model.CalendarEvent
import com.daraza.app.domain.model.CalendarEventKind
import com.daraza.app.domain.model.CollectionReminder
import com.daraza.app.domain.model.NotificationPreferences
import com.daraza.app.domain.model.PortfolioView
import com.daraza.app.domain.model.ReminderFeed
import com.daraza.app.domain.model.ReminderKind
import com.daraza.app.domain.model.isActionNeededToday
import com.daraza.app.domain.repository.PortfolioRepository
import com.daraza.app.domain.repository.SettingsRepository
import com.daraza.app.ui.components.AmountText
import com.daraza.app.ui.components.DarazaCard
import com.daraza.app.ui.components.EmptyState
import com.daraza.app.ui.components.InitialAvatar
import com.daraza.app.ui.components.LoadingView
import com.daraza.app.ui.components.PastelStatTile
import com.daraza.app.ui.components.PillSegmentedTabs
import com.daraza.app.ui.components.ScreenTopBar
import com.daraza.app.ui.components.SectionHeader
import com.daraza.app.ui.components.StatusBadgePill
import com.daraza.app.ui.components.TileTone
import com.daraza.app.ui.components.TintedCircleIcon
import com.daraza.app.ui.theme.AmountTextStyle
import com.daraza.app.ui.theme.DarazaTheme
import com.daraza.app.util.CurrencyFormatter
import com.daraza.app.util.DateFormatter
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

enum class RemindersTab(val labelRes: Int) {
    ALERTS(R.string.calendar_tab_alerts),
    CALENDAR(R.string.calendar_tab_calendar),
}

data class RemindersUiState(
    val isLoading: Boolean = true,
    val asOf: LocalDate = LocalDate.now(),
    val visibleMonth: YearMonth = YearMonth.from(LocalDate.now()),
    val selectedDate: LocalDate = LocalDate.now(),
    val feed: ReminderFeed = ReminderFeed.Empty,
    val calendarEvents: Map<LocalDate, List<CalendarEvent>> = emptyMap(),
    val prefs: NotificationPreferences = NotificationPreferences(),
)

class RemindersViewModel(
    portfolio: PortfolioRepository,
    settings: SettingsRepository,
    today: Flow<LocalDate>,
) : ViewModel() {
    private val initialMonth = MutableStateFlow<YearMonth?>(null)
    private val selectedDay = MutableStateFlow<LocalDate?>(null)

    val uiState: StateFlow<RemindersUiState> =
        combine(
            portfolio.observePortfolio(today),
            settings.notificationPreferences,
            initialMonth,
            selectedDay,
        ) { view: PortfolioView, prefs: NotificationPreferences, monthOverride: YearMonth?, selectedOverride: LocalDate? ->
            val activeMonth = monthOverride ?: YearMonth.from(view.asOf)
            val chosenDate = selectedOverride ?: view.asOf
            val feed = CollectionScheduleCalculator.compute(
                view = view,
                prefs = prefs.copy(
                    collectDayEnabled = true,
                    overdueEnabled = true,
                    dueSoonDays = prefs.dueSoonDays.coerceAtLeast(3),
                ),
                asOf = view.asOf,
            )
            val monthEvents = CollectionScheduleCalculator.eventsForMonth(view, activeMonth, view.asOf)
            RemindersUiState(
                isLoading = false,
                asOf = view.asOf,
                visibleMonth = activeMonth,
                selectedDate = chosenDate,
                feed = feed,
                calendarEvents = monthEvents,
                prefs = prefs,
            )
        }
            .catch { emit(RemindersUiState(isLoading = false)) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RemindersUiState())

    fun selectDate(date: LocalDate) {
        selectedDay.value = date
        initialMonth.value = YearMonth.from(date)
    }

    fun stepMonth(deltaMonths: Long, currentMonth: YearMonth, today: LocalDate) {
        val next = currentMonth.plusMonths(deltaMonths)
        initialMonth.value = next
        val currentSelected = selectedDay.value
        if (currentSelected == null || YearMonth.from(currentSelected) != next) {
            selectedDay.value = if (next == YearMonth.from(today)) today else next.atDay(1)
        }
    }

    fun jumpToToday(today: LocalDate) {
        initialMonth.value = YearMonth.from(today)
        selectedDay.value = today
    }

    companion object {
        fun factory(
            portfolio: PortfolioRepository,
            settings: SettingsRepository,
            today: Flow<LocalDate>,
        ) = viewModelFactory {
            initializer { RemindersViewModel(portfolio, settings, today) }
        }
    }
}

@Composable
fun RemindersRoute(
    initialTab: RemindersTab = RemindersTab.ALERTS,
    onBack: () -> Unit,
    onOpenLoan: (String) -> Unit,
    onRecordRepayment: (String) -> Unit,
    onOpenNotificationSettings: () -> Unit,
) {
    val container = LocalAppContainer.current
    val vm: RemindersViewModel = viewModel(
        factory = RemindersViewModel.factory(
            container.portfolioRepository,
            container.settingsRepository,
            container.todayTicker.today,
        ),
    )
    val state by vm.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var hasPermission by remember { mutableStateOf(container.reminderNotifier.hasPermission()) }

    LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        hasPermission = container.reminderNotifier.hasPermission()
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasPermission = container.reminderNotifier.hasPermission()
        container.reminderNotifier.syncSchedule(state.prefs)
    }

    RemindersScreen(
        state = state,
        initialTab = initialTab,
        hasPermission = hasPermission,
        onBack = onBack,
        onOpenLoan = onOpenLoan,
        onRecordRepayment = onRecordRepayment,
        onOpenSettings = onOpenNotificationSettings,
        onSelectDate = vm::selectDate,
        onPrevMonth = { vm.stepMonth(-1, state.visibleMonth, state.asOf) },
        onNextMonth = { vm.stepMonth(1, state.visibleMonth, state.asOf) },
        onJumpToday = { vm.jumpToToday(state.asOf) },
        onRequestPermission = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                permLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                }
                runCatching { context.startActivity(intent) }
            }
        },
    )
}

@Composable
fun RemindersScreen(
    state: RemindersUiState,
    initialTab: RemindersTab = RemindersTab.ALERTS,
    hasPermission: Boolean,
    onBack: () -> Unit,
    onOpenLoan: (String) -> Unit,
    onRecordRepayment: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onSelectDate: (LocalDate) -> Unit = {},
    onPrevMonth: () -> Unit = {},
    onNextMonth: () -> Unit = {},
    onJumpToday: () -> Unit = {},
    onRequestPermission: () -> Unit,
) {
    val ext = DarazaTheme.colors
    var selectedTab by remember(initialTab) { mutableStateOf(initialTab) }
    val todayItems = remember(state.feed.items) { state.feed.items.filter { it.kind.isActionNeededToday } }
    val upcomingItems = remember(state.feed.items) { state.feed.items.filter { !it.kind.isActionNeededToday } }

    Column(modifier = Modifier.fillMaxSize()) {
        ScreenTopBar(
            title = stringResource(R.string.calendar_title),
            onBack = onBack,
            actions = {
                IconButton(onClick = onOpenSettings, modifier = Modifier.size(Size.minTouchTarget)) {
                    Icon(
                        painter = painterResource(R.drawable.ic_nav_settings),
                        contentDescription = stringResource(R.string.reminders_settings_cd),
                    )
                }
            },
        )
        if (state.isLoading) {
            LoadingView()
            return
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = Spacing.screenHorizontal, vertical = Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            item(key = "tabs") {
                PillSegmentedTabs(
                    options = RemindersTab.entries,
                    selected = selectedTab,
                    label = { stringResource(it.labelRes) },
                    onSelected = { selectedTab = it },
                )
            }

            if (!hasPermission && selectedTab == RemindersTab.ALERTS) {
                item(key = "perm") {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        color = ext.amberTile,
                        border = BorderStroke(1.dp, ext.onAmberTile.copy(alpha = 0.18f)),
                    ) {
                        Column(modifier = Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                                TintedCircleIcon(
                                    icon = painterResource(R.drawable.ic_bell),
                                    containerColor = ext.onAmberTile,
                                    contentColor = MaterialTheme.colorScheme.surface,
                                    size = 38.dp,
                                    iconSize = 18.dp,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(stringResource(R.string.notif_perm_missing_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = ext.onAmberTile)
                                    Text(stringResource(R.string.notif_perm_missing_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Button(onClick = onRequestPermission, shape = RoundedCornerShape(50)) {
                                Text(stringResource(R.string.notif_perm_allow))
                            }
                        }
                    }
                }
            }

            when (selectedTab) {
                RemindersTab.ALERTS -> {
                    item(key = "summary") {
                        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                            PastelStatTile(stringResource(R.string.reminders_stat_overdue), Modifier.weight(1f).fillMaxHeight(), TileTone.ROSE) {
                                Text(state.feed.overdueCount.toString(), style = AmountTextStyle.Standard, color = ext.onRoseTile)
                            }
                            PastelStatTile(stringResource(R.string.reminders_stat_today), Modifier.weight(1f).fillMaxHeight(), TileTone.MINT) {
                                Text((state.feed.dueTodayCount + state.feed.collectTodayCount).toString(), style = AmountTextStyle.Standard, color = ext.onMintTile)
                            }
                            PastelStatTile(stringResource(R.string.reminders_stat_upcoming), Modifier.weight(1f).fillMaxHeight(), TileTone.TEAL) {
                                Text(state.feed.upcomingCount.toString(), style = AmountTextStyle.Standard, color = ext.onTealTile)
                            }
                        }
                    }

                    if (state.feed.items.isEmpty()) {
                        item(key = "empty") {
                            DarazaCard(modifier = Modifier.fillMaxWidth()) {
                                EmptyState(
                                    icon = painterResource(R.drawable.ic_bell),
                                    title = stringResource(R.string.reminders_empty_title),
                                    message = stringResource(R.string.reminders_empty_body),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }

                    if (todayItems.isNotEmpty()) {
                        item(key = "hdr_today") { SectionHeader(stringResource(R.string.reminders_section_today)) }
                        items(items = todayItems, key = { "today_${it.loanId}_${it.kind.name}" }) { item ->
                            ReminderRowCard(item, onOpenLoan, onRecordRepayment)
                        }
                    }

                    if (upcomingItems.isNotEmpty()) {
                        item(key = "hdr_upcoming") { SectionHeader(stringResource(R.string.reminders_section_upcoming)) }
                        items(items = upcomingItems, key = { "up_${it.loanId}_${it.kind.name}" }) { item ->
                            ReminderRowCard(item, onOpenLoan, onRecordRepayment)
                        }
                    }
                }

                RemindersTab.CALENDAR -> {
                    item(key = "cal_grid") {
                        DarazaCalendarCard(
                            month = state.visibleMonth,
                            today = state.asOf,
                            selectedDate = state.selectedDate,
                            eventsByDate = state.calendarEvents,
                            onSelectDate = onSelectDate,
                            onPrevMonth = onPrevMonth,
                            onNextMonth = onNextMonth,
                            onJumpToday = onJumpToday,
                        )
                    }
                    val selectedEvents = state.calendarEvents[state.selectedDate].orEmpty()
                    item(key = "cal_day_hdr") {
                        SectionHeader(stringResource(R.string.calendar_events_for_date, DateFormatter.format(state.selectedDate)))
                    }
                    if (selectedEvents.isEmpty()) {
                        item(key = "cal_day_empty") {
                            DarazaCard(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = stringResource(R.string.calendar_day_empty),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    } else {
                        items(items = selectedEvents, key = { it.id }) { ev ->
                            CalendarEventCard(ev, onOpenLoan, onRecordRepayment)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DarazaCalendarCard(
    month: YearMonth,
    today: LocalDate,
    selectedDate: LocalDate,
    eventsByDate: Map<LocalDate, List<CalendarEvent>>,
    onSelectDate: (LocalDate) -> Unit,
    onPrevMonth: () -> Unit,
    onNextMonth: () -> Unit,
    onJumpToday: () -> Unit,
) {
    val ext = DarazaTheme.colors
    val locale = LocalConfiguration.current.locales.get(0) ?: java.util.Locale.ENGLISH
    val monthTitle = remember(month, locale) {
        month.atDay(1).format(DateTimeFormatter.ofPattern("MMMM yyyy", locale))
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
    }
    val weekdays = remember(locale) {
        listOf(
            DayOfWeek.SUNDAY,
            DayOfWeek.MONDAY,
            DayOfWeek.TUESDAY,
            DayOfWeek.WEDNESDAY,
            DayOfWeek.THURSDAY,
            DayOfWeek.FRIDAY,
            DayOfWeek.SATURDAY,
        ).map { it.getDisplayName(TextStyle.NARROW, locale) }
    }
    val daysInMonth = month.lengthOfMonth()
    // Sunday = 0 .. Saturday = 6
    val leadingBlanks = month.atDay(1).dayOfWeek.value % 7
    val totalCells = leadingBlanks + daysInMonth
    val weekRows = (totalCells + 6) / 7

    DarazaCard(modifier = Modifier.fillMaxWidth(), contentPadding = Spacing.sm) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            IconButton(onClick = onPrevMonth, modifier = Modifier.size(36.dp)) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = stringResource(R.string.calendar_prev_month_cd))
            }
            Text(
                text = monthTitle,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            if (month != YearMonth.from(today) || selectedDate != today) {
                Surface(
                    onClick = onJumpToday,
                    shape = RoundedCornerShape(50),
                    color = ext.mintTile,
                    contentColor = ext.onMintTile,
                ) {
                    Text(
                        text = stringResource(R.string.calendar_today_btn),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = Spacing.sm, vertical = 4.dp),
                    )
                }
            }
            IconButton(onClick = onNextMonth, modifier = Modifier.size(36.dp)) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = stringResource(R.string.calendar_next_month_cd))
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(top = Spacing.xs, bottom = Spacing.xxs),
        ) {
            weekdays.forEach { label ->
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        for (row in 0 until weekRows) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                for (col in 0 until 7) {
                    val idx = row * 7 + col
                    val dayNum = idx - leadingBlanks + 1
                    if (dayNum in 1..daysInMonth) {
                        val date = month.atDay(dayNum)
                        val events = eventsByDate[date].orEmpty()
                        val isSelected = date == selectedDate
                        val isToday = date == today
                        CalendarDayCell(
                            dayNumber = dayNum,
                            isSelected = isSelected,
                            isToday = isToday,
                            events = events,
                            onClick = { onSelectDate(date) },
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        Spacer(modifier = Modifier.weight(1f).height(44.dp))
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(top = Spacing.sm),
            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CalendarLegendDot(MaterialTheme.colorScheme.primary, stringResource(R.string.calendar_legend_collect))
            CalendarLegendDot(ext.onRoseTile, stringResource(R.string.calendar_legend_overdue))
            CalendarLegendDot(ext.onTealTile, stringResource(R.string.calendar_legend_activity))
        }
    }
}

@Composable
private fun CalendarDayCell(
    dayNumber: Int,
    isSelected: Boolean,
    isToday: Boolean,
    events: List<CalendarEvent>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ext = DarazaTheme.colors
    val shape = RoundedCornerShape(12.dp)
    val bg = when {
        isSelected -> MaterialTheme.colorScheme.primary
        isToday -> ext.mintTile
        else -> Color.Transparent
    }
    val borderMod = if (!isSelected && isToday) {
        Modifier.border(1.dp, MaterialTheme.colorScheme.primary, shape)
    } else {
        Modifier
    }
    val textColor = when {
        isSelected -> MaterialTheme.colorScheme.onPrimary
        isToday -> ext.onMintTile
        else -> MaterialTheme.colorScheme.onSurface
    }
    val dotColors = remember(events, isSelected, ext) {
        events.map { ev ->
            if (isSelected) {
                ext.onHero
            } else {
                when (ev.kind) {
                    CalendarEventKind.OVERDUE_DUE_DATE -> ext.onRoseTile
                    CalendarEventKind.COLLECT_DAY, CalendarEventKind.MATURITY_DUE -> ext.incomeText
                    CalendarEventKind.REPAYMENT_RECORDED, CalendarEventKind.LOAN_DISBURSED -> ext.onTealTile
                }
            }
        }.distinct().take(3)
    }

    Box(
        modifier = modifier
            .height(44.dp)
            .clip(shape)
            .background(bg)
            .then(borderMod)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = dayNumber.toString(),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (isSelected || isToday) FontWeight.Bold else FontWeight.Medium,
                color = textColor,
            )
            if (dotColors.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    dotColors.forEach { dot ->
                        Box(modifier = Modifier.size(5.dp).background(dot, CircleShape))
                    }
                }
            } else {
                Spacer(modifier = Modifier.height(5.dp))
            }
        }
    }
}

@Composable
private fun CalendarLegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(modifier = Modifier.size(8.dp).background(color, CircleShape))
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private data class EventPresentation(
    val badge: String,
    val bg: Color,
    val fg: Color,
    val subtitle: String,
)

@Composable
private fun CalendarEventCard(
    event: CalendarEvent,
    onOpenLoan: (String) -> Unit,
    onRecordRepayment: (String) -> Unit,
) {
    val ext = DarazaTheme.colors
    val amountStr = CurrencyFormatter.formatInr(event.amount.amountInPaise)
    val pres = when (event.kind) {
        CalendarEventKind.OVERDUE_DUE_DATE -> EventPresentation(
            stringResource(R.string.reminders_badge_overdue),
            ext.roseTile,
            ext.onRoseTile,
            stringResource(R.string.calendar_sub_owed, amountStr),
        )
        CalendarEventKind.COLLECT_DAY -> EventPresentation(
            stringResource(R.string.reminders_badge_collect_today),
            ext.mintTile,
            ext.onMintTile,
            stringResource(R.string.calendar_sub_owed, amountStr),
        )
        CalendarEventKind.MATURITY_DUE -> EventPresentation(
            stringResource(R.string.calendar_badge_maturity),
            ext.amberTile,
            ext.onAmberTile,
            stringResource(R.string.calendar_sub_owed, amountStr),
        )
        CalendarEventKind.REPAYMENT_RECORDED -> EventPresentation(
            stringResource(R.string.calendar_badge_repayment),
            ext.tealTile,
            ext.onTealTile,
            stringResource(R.string.calendar_sub_paid, amountStr),
        )
        CalendarEventKind.LOAN_DISBURSED -> EventPresentation(
            stringResource(R.string.calendar_badge_loan),
            ext.amberTile,
            ext.onAmberTile,
            stringResource(R.string.calendar_sub_lent, amountStr),
        )
    }
    val canPay = event.kind == CalendarEventKind.OVERDUE_DUE_DATE ||
        event.kind == CalendarEventKind.COLLECT_DAY ||
        event.kind == CalendarEventKind.MATURITY_DUE

    DarazaCard(modifier = Modifier.fillMaxWidth(), onClick = { onOpenLoan(event.loanId) }) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                InitialAvatar(event.borrowerName, size = 42.dp)
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        Text(
                            text = event.borrowerName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        StatusBadgePill(pres.badge, pres.bg, pres.fg)
                    }
                    Text(pres.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                AmountText(event.amount, style = AmountTextStyle.Compact)
            }
            if (canPay) {
                Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    OutlinedButton(
                        onClick = { onOpenLoan(event.loanId) },
                        shape = RoundedCornerShape(50),
                        contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xs),
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    ) { Text(stringResource(R.string.reminders_action_open), textAlign = TextAlign.Center) }
                    Button(
                        onClick = { onRecordRepayment(event.loanId) },
                        shape = RoundedCornerShape(50),
                        contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xs),
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    ) { Text(stringResource(R.string.reminders_action_collect), textAlign = TextAlign.Center) }
                }
            }
        }
    }
}

@Composable
private fun ReminderRowCard(
    item: CollectionReminder,
    onOpenLoan: (String) -> Unit,
    onRecordRepayment: (String) -> Unit,
) {
    val ext = DarazaTheme.colors
    val (badgeText, badgeBg, badgeFg) = when (item.kind) {
        ReminderKind.OVERDUE -> Triple(stringResource(R.string.reminders_badge_overdue), ext.roseTile, ext.onRoseTile)
        ReminderKind.DUE_TODAY -> Triple(stringResource(R.string.reminders_badge_due_today), ext.amberTile, ext.onAmberTile)
        ReminderKind.COLLECT_INTEREST_TODAY -> Triple(stringResource(R.string.reminders_badge_collect_today), ext.mintTile, ext.onMintTile)
        ReminderKind.DUE_SOON -> Triple(stringResource(R.string.reminders_badge_due_soon), ext.amberTile, ext.onAmberTile)
        ReminderKind.UPCOMING_COLLECT_DAY -> Triple(stringResource(R.string.reminders_badge_upcoming), ext.tealTile, ext.onTealTile)
    }
    val desc = when (item.kind) {
        ReminderKind.OVERDUE -> pluralStringResource(R.plurals.reminders_desc_overdue_days, item.daysDelta, item.daysDelta)
        ReminderKind.DUE_TODAY -> stringResource(R.string.reminders_desc_due_today)
        ReminderKind.COLLECT_INTEREST_TODAY -> stringResource(R.string.reminders_desc_collect_today, CurrencyFormatter.formatInr(item.accruedInterest.amountInPaise))
        ReminderKind.DUE_SOON -> pluralStringResource(R.plurals.reminders_desc_due_in, item.daysDelta, item.daysDelta, DateFormatter.format(item.triggerDate))
        ReminderKind.UPCOMING_COLLECT_DAY -> pluralStringResource(R.plurals.reminders_desc_collect_in, item.daysDelta, item.daysDelta, DateFormatter.format(item.triggerDate))
    }

    DarazaCard(modifier = Modifier.fillMaxWidth(), onClick = { onOpenLoan(item.loanId) }) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                InitialAvatar(item.borrowerName, size = 44.dp)
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        Text(
                            text = item.borrowerName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        StatusBadgePill(badgeText, badgeBg, badgeFg)
                    }
                    Text(
                        text = desc,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (item.kind == ReminderKind.OVERDUE) ext.onRoseTile else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                AmountText(item.outstanding, style = AmountTextStyle.Compact)
            }
            Row(
                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                OutlinedButton(
                    onClick = { onOpenLoan(item.loanId) },
                    shape = RoundedCornerShape(50),
                    contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xs),
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                ) {
                    Text(stringResource(R.string.reminders_action_open), textAlign = TextAlign.Center)
                }
                Button(
                    onClick = { onRecordRepayment(item.loanId) },
                    shape = RoundedCornerShape(50),
                    contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xs),
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                ) {
                    Text(stringResource(R.string.reminders_action_collect), textAlign = TextAlign.Center)
                }
            }
        }
    }
}
