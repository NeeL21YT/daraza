package com.daraza.app.feature.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.daraza.app.domain.finance.CollectionScheduleCalculator
import com.daraza.app.domain.model.ActivityItem
import com.daraza.app.domain.model.NotificationPreferences
import com.daraza.app.domain.model.PortfolioSummary
import com.daraza.app.domain.model.ReminderFeed
import com.daraza.app.domain.repository.PortfolioRepository
import com.daraza.app.domain.repository.SettingsRepository
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn

data class DashboardUiState(
    val isLoading: Boolean = true,
    val hasError: Boolean = false,
    val summary: PortfolioSummary = PortfolioSummary.Empty,
    val recent: List<ActivityItem> = emptyList(),
    val reminders: ReminderFeed = ReminderFeed.Empty,
)

/**
 * The dashboard. Every number is a sum of `LoanBalanceCalculator` results produced by the portfolio repository;
 * nothing is hard-coded or calculated here. It re-emits by itself when any loan, repayment or rate changes.
 */
class DashboardViewModel(
    portfolio: PortfolioRepository,
    today: Flow<LocalDate>,
    settings: SettingsRepository? = null,
) : ViewModel() {
    private val notifPrefsFlow: Flow<NotificationPreferences> =
        settings?.notificationPreferences ?: flowOf(NotificationPreferences())

    val uiState: StateFlow<DashboardUiState> =
        combine(
            portfolio.observePortfolio(today),
            portfolio.observeRecentActivity(RECENT_LIMIT),
            notifPrefsFlow,
        ) { view, recent, prefs ->
            val feed = CollectionScheduleCalculator.compute(
                view = view,
                prefs = prefs.copy(collectDayEnabled = true, overdueEnabled = true, dueSoonDays = prefs.dueSoonDays.coerceAtLeast(3)),
                asOf = view.asOf,
            )
            DashboardUiState(isLoading = false, summary = view.summary, recent = recent, reminders = feed)
        }
            .catch { emit(DashboardUiState(isLoading = false, hasError = true)) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DashboardUiState())

    companion object {
        const val RECENT_LIMIT = 5
        fun factory(
            portfolio: PortfolioRepository,
            today: Flow<LocalDate>,
            settings: SettingsRepository? = null,
        ) = viewModelFactory { initializer { DashboardViewModel(portfolio, today, settings) } }
    }
}
