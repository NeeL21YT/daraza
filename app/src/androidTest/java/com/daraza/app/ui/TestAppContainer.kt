package com.daraza.app.ui

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.daraza.app.ai.local.LocalInferenceEngine
import com.daraza.app.ai.local.LocalModelManager
import com.daraza.app.core.common.AppContainer
import com.daraza.app.core.common.NotificationDispatchResult
import com.daraza.app.core.common.ReminderNotifier
import com.daraza.app.core.common.TodayTicker
import com.daraza.app.data.backup.BackupService
import com.daraza.app.data.local.DarazaDatabase
import com.daraza.app.data.repository.RoomLendingRepositories
import com.daraza.app.data.repository.RoomPortfolioRepository
import com.daraza.app.domain.model.AppLanguage
import com.daraza.app.domain.model.NotificationPreferences
import com.daraza.app.domain.model.TextSize
import com.daraza.app.domain.model.ThemeMode
import com.daraza.app.domain.repository.AppMetaRepository
import com.daraza.app.domain.repository.BorrowerRepository
import com.daraza.app.domain.repository.InterestRepository
import com.daraza.app.domain.repository.LoanRepository
import com.daraza.app.domain.repository.PortfolioRepository
import com.daraza.app.domain.repository.RepaymentRepository
import com.daraza.app.domain.repository.SettingsRepository
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/**
 * A full app container over a fresh in-memory Room database and a fixed clock ("today" = 31 Dec 2027, India),
 * so UI tests run the REAL repositories, engine and navigation with deterministic dates.
 */
class TestAppContainer : AppContainer {
    val db: DarazaDatabase = DarazaDatabase.configure(
        Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), DarazaDatabase::class.java),
    ).allowMainThreadQueries().build()

    override val clock: Clock = Clock.fixed(Instant.parse("2027-12-31T06:30:00Z"), ZoneId.of("Asia/Kolkata"))
    private val lending = RoomLendingRepositories(db, clock)

    override val borrowerRepository: BorrowerRepository = lending.borrowers
    override val interestRepository: InterestRepository = lending.interest
    override val loanRepository: LoanRepository = lending.loans
    override val repaymentRepository: RepaymentRepository = lending.repayments
    override val portfolioRepository: PortfolioRepository = RoomPortfolioRepository(db)
    override val todayTicker: TodayTicker = TodayTicker(clock)
    override val backupService: BackupService = BackupService(ApplicationProvider.getApplicationContext(), db)
    override val reminderNotifier: ReminderNotifier = object : ReminderNotifier {
        override fun ensureChannel() {}
        override fun hasPermission(): Boolean = true
        override fun syncSchedule(prefs: NotificationPreferences) {}
        override suspend fun checkAndNotify(force: Boolean, sendSampleIfEmpty: Boolean) = NotificationDispatchResult.NoDueReminders
    }

    override val settingsRepository: SettingsRepository = object : SettingsRepository {
        private val theme = MutableStateFlow(ThemeMode.LIGHT)
        private val size = MutableStateFlow(TextSize.STANDARD)
        private val language = MutableStateFlow(AppLanguage.ENGLISH)
        private val notifications = MutableStateFlow(NotificationPreferences())
        // UI tests start inside the app; onboarding is covered separately.
        private val onboarding = MutableStateFlow(true)
        override val themeMode = theme
        override suspend fun setThemeMode(mode: ThemeMode) { theme.value = mode }
        override val textSize = size
        override suspend fun setTextSize(size: TextSize) { this.size.value = size }
        override val appLanguage = language
        override suspend fun setAppLanguage(language: AppLanguage) { this.language.value = language }
        override val notificationPreferences = notifications
        override suspend fun setNotificationPreferences(prefs: NotificationPreferences) { this.notifications.value = prefs }
        override val onboardingCompleted = onboarding
        override suspend fun setOnboardingCompleted(completed: Boolean) { onboarding.value = completed }
    }
    override val appMetaRepository: AppMetaRepository = object : AppMetaRepository {
        private val map = HashMap<String, String>()
        override suspend fun get(name: String) = map[name]
        override suspend fun putIfAbsent(name: String, value: String) = map.putIfAbsent(name, value) == null
    }

    /** Stage 4 services over the SAME database, with scripted providers, a fake microphone and an in-memory vault. */
    override val localModelManager: LocalModelManager = LocalModelManager(ApplicationProvider.getApplicationContext())
    override val localInferenceEngine: LocalInferenceEngine = LocalInferenceEngine(ApplicationProvider.getApplicationContext())

    val testAi: com.daraza.app.ai.TestAi = com.daraza.app.ai.TestAiFactory.build(
        ApplicationProvider.getApplicationContext(), db, lending, clock, java.time.LocalDate.now(clock),
        isHindi = { settingsRepository.appLanguage.first() == AppLanguage.HINDI },
        localInferenceEngine = localInferenceEngine,
    )
    override val ai: com.daraza.app.ai.AiServices = testAi.services

    fun close() {
        localInferenceEngine.close()
        db.close()
    }
}
