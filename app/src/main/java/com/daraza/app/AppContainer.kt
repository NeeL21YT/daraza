package com.daraza.app

import android.content.Context
import com.daraza.app.ai.AiServices
import com.daraza.app.ai.local.LocalModelManager
import com.daraza.app.ai.local.LocalInferenceEngine
import com.daraza.app.core.common.AppContainer
import com.daraza.app.core.common.ReminderNotifier
import com.daraza.app.core.common.TodayTicker
import com.daraza.app.data.backup.BackupService
import com.daraza.app.data.local.DarazaDatabase
import com.daraza.app.data.local.settingsDataStore
import com.daraza.app.data.notifications.AndroidReminderNotifier
import com.daraza.app.data.repository.DataStoreSettingsRepository
import com.daraza.app.data.repository.RoomPortfolioRepository
import com.daraza.app.data.repository.RoomAppMetaRepository
import com.daraza.app.data.repository.RoomLendingRepositories
import com.daraza.app.domain.model.AppLanguage
import com.daraza.app.domain.repository.BorrowerRepository
import com.daraza.app.domain.repository.InterestRepository
import com.daraza.app.domain.repository.LoanRepository
import com.daraza.app.domain.repository.RepaymentRepository
import java.time.Clock
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import com.daraza.app.domain.repository.AppMetaRepository
import com.daraza.app.domain.repository.PortfolioRepository
import com.daraza.app.domain.repository.SettingsRepository

/**
 * Composition root: the only place that knows concrete implementations.
 * Everything is lazy, so nothing (notably the database) is opened until first use.
 */
class DefaultAppContainer(context: Context) : AppContainer {
    private val appContext = context.applicationContext

    private val database: DarazaDatabase by lazy { DarazaDatabase.create(appContext) }

    /**
     * "Today" for financial rules (e.g. no repayments dated in the future) is the calendar date in India, NOT the
     * device's time zone, so a phone set to another zone cannot change what counts as a valid date.
     */
    private val financialClock: Clock = Clock.system(ZoneId.of("Asia/Kolkata"))
    override val clock: Clock get() = financialClock

    private val lending: RoomLendingRepositories by lazy { RoomLendingRepositories(database, financialClock) }

    override val settingsRepository: SettingsRepository by lazy {
        DataStoreSettingsRepository(appContext.settingsDataStore)
    }
    override val portfolioRepository: PortfolioRepository by lazy { RoomPortfolioRepository(database) }
    override val todayTicker: TodayTicker = TodayTicker(financialClock)
    override val appMetaRepository: AppMetaRepository by lazy {
        RoomAppMetaRepository(database.appMetaDao())
    }
    override val backupService: BackupService by lazy { BackupService(appContext, database) }
    override val localModelManager: LocalModelManager by lazy { LocalModelManager(appContext) }
    override val localInferenceEngine: LocalInferenceEngine by lazy { LocalInferenceEngine(appContext) }
    override val reminderNotifier: ReminderNotifier by lazy {
        AndroidReminderNotifier(appContext, portfolioRepository, settingsRepository, financialClock)
    }
    override val borrowerRepository: BorrowerRepository get() = lending.borrowers
    override val interestRepository: InterestRepository get() = lending.interest
    override val loanRepository: LoanRepository get() = lending.loans
    override val repaymentRepository: RepaymentRepository get() = lending.repayments

    override val ai: AiServices by lazy {
        AiServices.create(
            appContext, database.conversationDao(), portfolioRepository, borrowerRepository, loanRepository, repaymentRepository,
            financialClock, today = { todayTicker.today.value },
            isHindi = { settingsRepository.appLanguage.first() == AppLanguage.HINDI },
            localInferenceEngine = localInferenceEngine,
            localModelManager = localModelManager,
        )
    }
}
