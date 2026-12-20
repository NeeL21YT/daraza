package com.daraza.app.core.common

import androidx.compose.runtime.staticCompositionLocalOf
import com.daraza.app.data.backup.BackupService
import com.daraza.app.ai.local.LocalModelManager
import com.daraza.app.ai.local.LocalInferenceEngine
import com.daraza.app.domain.repository.AppMetaRepository
import com.daraza.app.domain.repository.BorrowerRepository
import com.daraza.app.domain.repository.InterestRepository
import com.daraza.app.domain.repository.LoanRepository
import com.daraza.app.domain.repository.RepaymentRepository
import com.daraza.app.domain.repository.PortfolioRepository
import com.daraza.app.domain.repository.SettingsRepository

/**
 * Manual dependency container. Features depend on these domain interfaces only, so
 * implementations (Room, DataStore, future AI/voice providers) can be swapped in
 * `DefaultAppContainer` without touching feature code.
 */
/**
 * "Today" for the UI, in India. Screens collect [today]; it is refreshed when the app returns to the foreground so
 * balances re-value on a new day. (The financial engine itself is clock-free; this only supplies the valuation date.)
 */
class TodayTicker(private val clock: java.time.Clock) {
    private val _today = kotlinx.coroutines.flow.MutableStateFlow(java.time.LocalDate.now(clock))
    val today: kotlinx.coroutines.flow.StateFlow<java.time.LocalDate> = _today
    fun refresh() { _today.value = java.time.LocalDate.now(clock) }
}

interface AppContainer {
    /** Stage 4: assistant, AI providers, secure credentials and voice. Manual lending features never depend on it. */
    val ai: com.daraza.app.ai.AiServices
    val settingsRepository: SettingsRepository
    val portfolioRepository: PortfolioRepository
    val appMetaRepository: AppMetaRepository
    val backupService: BackupService
    val localModelManager: LocalModelManager
    val localInferenceEngine: LocalInferenceEngine
    val reminderNotifier: ReminderNotifier

    // Lending data (Stage 2 repositories, used by the Stage 3 screens).
    val borrowerRepository: BorrowerRepository
    val interestRepository: InterestRepository
    val loanRepository: LoanRepository
    val repaymentRepository: RepaymentRepository
    val todayTicker: TodayTicker

    /** India-time clock used for "today" and for stamping new records. */
    val clock: java.time.Clock
}

val LocalAppContainer = staticCompositionLocalOf<AppContainer> {
    error("AppContainer not provided. Wrap content in CompositionLocalProvider(LocalAppContainer provides ...).")
}

/** Shows a short confirmation or error message (a snackbar) from any screen. Provided by `DarazaApp`. */
val LocalSnackbar = staticCompositionLocalOf<(String) -> Unit> { {} }
