package com.daraza.app.core.navigation

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.daraza.app.R
import com.daraza.app.ai.provider.ProviderId
import com.daraza.app.feature.ai.PinSettingsRoute
import com.daraza.app.feature.ai.ProviderSettingsRoute
import com.daraza.app.feature.ai.VoiceSettingsRoute
import com.daraza.app.feature.assistant.AssistantNav
import com.daraza.app.feature.assistant.AssistantRoute
import com.daraza.app.feature.analytics.AnalyticsRoute
import com.daraza.app.feature.borrower.BorrowerDetailsRoute
import com.daraza.app.feature.borrower.BorrowerFormRoute
import com.daraza.app.feature.borrower.BorrowerListRoute
import com.daraza.app.feature.dashboard.DashboardActions
import com.daraza.app.feature.dashboard.DashboardRoute
import com.daraza.app.feature.loan.CreateLoanRoute
import com.daraza.app.feature.loan.LoanDetailsActions
import com.daraza.app.feature.loan.LoanDetailsRoute
import com.daraza.app.feature.loan.LoanEditRoute
import com.daraza.app.feature.loan.LoanPickerRoute
import com.daraza.app.feature.loan.RateChangeRoute
import com.daraza.app.feature.loan.TransactionHistoryRoute
import com.daraza.app.feature.notifications.NotificationSettingsRoute
import com.daraza.app.feature.notifications.RemindersRoute
import com.daraza.app.feature.notifications.RemindersTab
import com.daraza.app.feature.repayment.RepaymentHistoryRoute
import com.daraza.app.feature.repayment.RepaymentRoute
import com.daraza.app.feature.settings.BackupRoute
import com.daraza.app.feature.settings.ImportExportRoute
import com.daraza.app.feature.settings.SettingsRoute

@Composable
fun DarazaNavHost(
    navController: NavHostController,
    onShowMessage: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val nav = navController
    val back: () -> Unit = { nav.popBackStack() }
    fun stringArg(entry: androidx.navigation.NavBackStackEntry, key: String): String = requireNotNull(entry.arguments?.getString(key)) { "missing $key" }
    val loanArg = listOf(navArgument(Routes.ARG_LOAN_ID) { type = NavType.StringType })
    val borrowerArg = listOf(navArgument(Routes.ARG_BORROWER_ID) { type = NavType.StringType })

    // Short fades only: no sliding or scaling on low-end hardware.
    NavHost(
        navController = nav,
        startDestination = DarazaDestination.start.route,
        modifier = modifier,
        enterTransition = { fadeIn(tween(120)) },
        exitTransition = { fadeOut(tween(90)) },
        popEnterTransition = { fadeIn(tween(120)) },
        popExitTransition = { fadeOut(tween(90)) },
    ) {
        // ------------------------------------------------ the four tabs
        composable(DarazaDestination.Home.route) {
            DashboardRoute(
                DashboardActions(
                    onAddBorrower = { nav.navigate(Routes.ADD_BORROWER) },
                    onCreateLoan = { nav.navigate(Routes.createLoan()) },
                    onRecordRepayment = { nav.navigate(Routes.PICK_LOAN) },
                    onViewLedger = { nav.navigateToTopLevel(DarazaDestination.Ledger) },
                    onAskDaraza = { nav.navigateToTopLevel(DarazaDestination.Assistant) },
                    onMicClick = { nav.navigateToTopLevel(DarazaDestination.Assistant) },
                    onOpenAnalytics = { nav.navigateToTopLevel(DarazaDestination.Analytics) },
                    onOpenReminders = { nav.navigate(Routes.REMINDERS) },
                    onOpenCalendar = { nav.navigate(Routes.CALENDAR) },
                    onOpenReminderLoan = { nav.navigate(Routes.loan(it)) },
                ),
            )
        }
        composable(DarazaDestination.Analytics.route) {
            AnalyticsRoute(onOpenExport = { nav.navigate(Routes.IMPORT_EXPORT) })
        }
        composable(DarazaDestination.Ledger.route) {
            BorrowerListRoute(
                onOpenBorrower = { nav.navigate(Routes.borrower(it)) },
                onAddBorrower = { nav.navigate(Routes.ADD_BORROWER) },
                onCreateLoan = { nav.navigate(Routes.createLoan()) },
                onOpenCalendar = { nav.navigate(Routes.CALENDAR) },
            )
        }
        composable(DarazaDestination.Assistant.route) {
            AssistantRoute(
                AssistantNav(
                    onOpenLoan = { nav.navigate(Routes.loan(it)) },
                    onOpenBorrower = { nav.navigate(Routes.borrower(it)) },
                    onOpenAiSettings = { nav.navigate(if (it == ProviderId.GEMINI) Routes.AI_GEMINI else Routes.AI_SARVAM) },
                    onOpenSettings = { nav.navigateToTopLevel(DarazaDestination.Settings) },
                    onOpenAnalytics = { nav.navigateToTopLevel(DarazaDestination.Analytics) },
                ),
            )
        }
        composable(DarazaDestination.Settings.route) {
            SettingsRoute(
                onOpenGemini = { nav.navigate(Routes.AI_GEMINI) }, onOpenSarvam = { nav.navigate(Routes.AI_SARVAM) },
                onOpenVoice = { nav.navigate(Routes.AI_VOICE) }, onOpenPin = { nav.navigate(Routes.AI_PIN) },
                onOpenBackup = { nav.navigate(Routes.BACKUP) },
                onOpenImportExport = { nav.navigate(Routes.IMPORT_EXPORT) },
                onOpenNotifications = { nav.navigate(Routes.NOTIFICATIONS) },
            )
        }

        // ------------------------------------------------ Reminders, calendar, AI, voice and backup settings
        composable(Routes.REMINDERS) {
            RemindersRoute(
                initialTab = RemindersTab.ALERTS,
                onBack = back,
                onOpenLoan = { nav.navigate(Routes.loan(it)) },
                onRecordRepayment = { nav.navigate(Routes.repay(it)) },
                onOpenNotificationSettings = { nav.navigate(Routes.NOTIFICATIONS) },
            )
        }
        composable(Routes.CALENDAR) {
            RemindersRoute(
                initialTab = RemindersTab.CALENDAR,
                onBack = back,
                onOpenLoan = { nav.navigate(Routes.loan(it)) },
                onRecordRepayment = { nav.navigate(Routes.repay(it)) },
                onOpenNotificationSettings = { nav.navigate(Routes.NOTIFICATIONS) },
            )
        }
        composable(Routes.NOTIFICATIONS) {
            NotificationSettingsRoute(
                onBack = back,
                onOpenReminders = { nav.navigate(Routes.REMINDERS) },
            )
        }
        composable(Routes.BACKUP) { BackupRoute(onBack = back) }
        composable(Routes.IMPORT_EXPORT) { ImportExportRoute(onBack = back) }
        composable(Routes.AI_GEMINI) { ProviderSettingsRoute(ProviderId.GEMINI, onBack = back, onSetUpPin = { nav.navigate(Routes.AI_PIN) }) }
        composable(Routes.AI_SARVAM) { ProviderSettingsRoute(ProviderId.SARVAM, onBack = back, onSetUpPin = { nav.navigate(Routes.AI_PIN) }) }
        composable(Routes.AI_VOICE) { VoiceSettingsRoute(onBack = back) }
        composable(Routes.AI_PIN) { PinSettingsRoute(onBack = back) }

        // ------------------------------------------------ borrowers
        composable(Routes.ADD_BORROWER) {
            BorrowerFormRoute(
                borrowerId = null, onBack = back,
                onSaved = { id -> nav.navigate(Routes.borrower(id)) { popUpTo(Routes.ADD_BORROWER) { inclusive = true } } },
            )
        }
        composable(Routes.BORROWER, arguments = borrowerArg) { entry ->
            val id = stringArg(entry, Routes.ARG_BORROWER_ID)
            BorrowerDetailsRoute(
                borrowerId = id, onBack = back,
                onEdit = { nav.navigate(Routes.borrowerEdit(id)) },
                onAddLoan = { nav.navigate(Routes.createLoan(id)) },
                onOpenLoan = { nav.navigate(Routes.loan(it)) },
            )
        }
        composable(Routes.BORROWER_EDIT, arguments = borrowerArg) { entry ->
            BorrowerFormRoute(borrowerId = stringArg(entry, Routes.ARG_BORROWER_ID), onBack = back, onSaved = { back() })
        }

        // ------------------------------------------------ loans
        composable(
            Routes.CREATE_LOAN,
            arguments = listOf(navArgument(Routes.ARG_BORROWER_ID) { type = NavType.StringType; nullable = true; defaultValue = null }),
        ) { entry ->
            CreateLoanRoute(
                initialBorrowerId = entry.arguments?.getString(Routes.ARG_BORROWER_ID),
                onClose = back,
                onCreated = { id -> nav.navigate(Routes.loan(id)) { popUpTo(Routes.CREATE_LOAN) { inclusive = true } } },
            )
        }
        composable(Routes.PICK_LOAN) {
            LoanPickerRoute(
                onBack = back,
                onPick = { id -> nav.navigate(Routes.repay(id)) { popUpTo(Routes.PICK_LOAN) { inclusive = true } } },
                onCreateLoan = { nav.navigate(Routes.createLoan()) { popUpTo(Routes.PICK_LOAN) { inclusive = true } } },
            )
        }
        composable(Routes.LOAN, arguments = loanArg) { entry ->
            val id = stringArg(entry, Routes.ARG_LOAN_ID)
            LoanDetailsRoute(
                loanId = id,
                actions = LoanDetailsActions(
                    onBack = back,
                    onRecordRepayment = { nav.navigate(Routes.repay(id)) },
                    onSettle = { nav.navigate(Routes.repay(id, settle = true)) },
                    onEdit = { nav.navigate(Routes.editLoan(id)) },
                    onRepaymentHistory = { nav.navigate(Routes.repayments(id)) },
                    onTransactionHistory = { nav.navigate(Routes.ledger(id)) },
                    onOpenBorrower = { nav.navigate(Routes.borrower(it)) },
                ),
            )
        }
        composable(
            Routes.LOAN_REPAY,
            arguments = loanArg + listOf(
                navArgument(Routes.ARG_SETTLE) { type = NavType.BoolType; defaultValue = false },
                navArgument(Routes.ARG_REPLACE) { type = NavType.StringType; nullable = true; defaultValue = null },
            ),
        ) { entry ->
            RepaymentRoute(
                loanId = stringArg(entry, Routes.ARG_LOAN_ID),
                settle = entry.arguments?.getBoolean(Routes.ARG_SETTLE) ?: false,
                replaceRepaymentId = entry.arguments?.getString(Routes.ARG_REPLACE),
                onBack = back, onSaved = { back() },
            )
        }
        composable(Routes.LOAN_REPAYMENTS, arguments = loanArg) { entry ->
            val id = stringArg(entry, Routes.ARG_LOAN_ID)
            RepaymentHistoryRoute(loanId = id, onBack = back, onCorrect = { repaymentId -> nav.navigate(Routes.repay(id, replaceRepaymentId = repaymentId)) })
        }
        composable(Routes.LOAN_LEDGER, arguments = loanArg) { entry ->
            TransactionHistoryRoute(loanId = stringArg(entry, Routes.ARG_LOAN_ID), onBack = back)
        }
        composable(Routes.LOAN_EDIT, arguments = loanArg) { entry ->
            val id = stringArg(entry, Routes.ARG_LOAN_ID)
            LoanEditRoute(loanId = id, onBack = back, onChangeRate = { nav.navigate(Routes.changeRate(id)) }, onSaved = { back() })
        }
        composable(Routes.LOAN_RATE, arguments = loanArg) { entry ->
            RateChangeRoute(loanId = stringArg(entry, Routes.ARG_LOAN_ID), onBack = back, onSaved = { back() })
        }
    }
}
