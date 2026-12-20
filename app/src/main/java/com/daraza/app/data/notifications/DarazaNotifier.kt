package com.daraza.app.data.notifications

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.daraza.app.MainActivity
import com.daraza.app.R
import com.daraza.app.core.common.NotificationDispatchResult
import com.daraza.app.core.common.ReminderNotifier
import com.daraza.app.core.navigation.Routes
import com.daraza.app.domain.finance.CollectionScheduleCalculator
import com.daraza.app.domain.model.AppLanguage
import com.daraza.app.domain.model.CollectionReminder
import com.daraza.app.domain.model.NotificationPreferences
import com.daraza.app.domain.model.ReminderKind
import com.daraza.app.domain.repository.PortfolioRepository
import com.daraza.app.domain.repository.SettingsRepository
import com.daraza.app.util.CurrencyFormatter
import java.time.Clock
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

object DarazaNotificationContract {
    const val EXTRA_NAV_ROUTE = "com.daraza.app.extra.NAV_ROUTE"
    const val ACTION_CHECK_REMINDERS = "com.daraza.app.action.CHECK_REMINDERS"
    const val CHANNEL_REMINDERS = "daraza_collection_reminders"
}

/**
 * Local Android notification scheduler and builder powered by Daraza's real lending engine.
 * Posts localized (English / Hindi) notifications with direct loan/reminders deep links.
 */
class AndroidReminderNotifier(
    context: Context,
    private val portfolio: PortfolioRepository,
    private val settings: SettingsRepository,
    private val clock: Clock,
) : ReminderNotifier {

    private val appContext = context.applicationContext
    private val postMutex = Mutex()
    private val statePrefs by lazy {
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    override fun ensureChannel() {
        val mgr = appContext.getSystemService(NotificationManager::class.java) ?: return
        val localized = localizedContext(AppLanguage.Default)
        val channel = NotificationChannel(
            DarazaNotificationContract.CHANNEL_REMINDERS,
            localized.getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = localized.getString(R.string.notif_channel_desc)
            enableVibration(true)
        }
        mgr.createNotificationChannel(channel)
    }

    override fun hasPermission(): Boolean {
        val runtimeGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        return runtimeGranted && NotificationManagerCompat.from(appContext).areNotificationsEnabled()
    }

    override fun syncSchedule(prefs: NotificationPreferences) {
        val alarmManager = appContext.getSystemService(AlarmManager::class.java) ?: return
        val pi = reminderBroadcastPendingIntent(PendingIntent.FLAG_UPDATE_CURRENT)
        if (!prefs.enabled) {
            alarmManager.cancel(pi)
            return
        }
        val triggerAtMillis = nextTriggerMillis(clock, prefs.reminderHour)
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
    }

    @SuppressLint("MissingPermission")
    override suspend fun checkAndNotify(force: Boolean, sendSampleIfEmpty: Boolean): NotificationDispatchResult =
        postMutex.withLock {
            val prefs = settings.notificationPreferences.first()
            if (!prefs.enabled) return@withLock NotificationDispatchResult.Disabled
            if (!hasPermission()) return@withLock NotificationDispatchResult.PermissionDenied

            ensureChannel()
            val language = settings.appLanguage.first()
            val resCtx = localizedContext(language)
            // Update channel display name to match active language as well.
            updateChannelLanguage(resCtx)

            val today = LocalDate.now(clock)
            val view = portfolio.observePortfolio(flowOf(today)).first()
            val feed = CollectionScheduleCalculator.compute(view, prefs, today)

            if (feed.items.isEmpty()) {
                if (!sendSampleIfEmpty) return@withLock NotificationDispatchResult.NoDueReminders
                postSampleNotification(resCtx)
                return@withLock NotificationDispatchResult.Posted(count = 1, isSample = true)
            }

            val fingerprint = buildString {
                append(today)
                append('|')
                feed.items.take(MAX_ITEMS_TO_POST).forEach {
                    append(it.loanId).append(':').append(it.kind.name).append(':').append(it.triggerDate).append(';')
                }
            }
            if (!force && statePrefs.getString(KEY_LAST_FINGERPRINT, null) == fingerprint) {
                return@withLock NotificationDispatchResult.AlreadySentToday
            }

            val nm = NotificationManagerCompat.from(appContext)
            val topItems = feed.items.take(MAX_ITEMS_TO_POST)
            val dateFmt = DateTimeFormatter.ofPattern("d MMM yyyy", language.toLocale())

            topItems.forEachIndexed { index, item ->
                val (title, body) = formatReminderText(resCtx, item, dateFmt)
                val tapIntent = deepLinkPendingIntent(
                    route = Routes.loan(item.loanId),
                    requestCode = REQUEST_CODE_LOAN_BASE + index,
                )
                val notification = NotificationCompat.Builder(appContext, DarazaNotificationContract.CHANNEL_REMINDERS)
                    .setSmallIcon(R.drawable.ic_bell)
                    .setColor(EMERALD_ACCENT_ARGB)
                    .setContentTitle(title)
                    .setContentText(body)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                    .setCategory(NotificationCompat.CATEGORY_REMINDER)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .setAutoCancel(true)
                    .setContentIntent(tapIntent)
                    .setGroup(GROUP_KEY_REMINDERS)
                    .build()
                nm.notify(NOTIF_ID_ITEM_BASE + index, notification)
            }

            if (feed.items.size > 1) {
                val summaryTitle = resCtx.getString(R.string.notif_summary_title, feed.items.size)
                val summaryBody = resCtx.getString(R.string.notif_summary_body, feed.urgentCount, feed.upcomingCount)
                val inbox = NotificationCompat.InboxStyle().setBigContentTitle(summaryTitle).setSummaryText(summaryBody)
                topItems.forEach { item ->
                    val (t, _) = formatReminderText(resCtx, item, dateFmt)
                    inbox.addLine(t)
                }
                val summaryNotif = NotificationCompat.Builder(appContext, DarazaNotificationContract.CHANNEL_REMINDERS)
                    .setSmallIcon(R.drawable.ic_bell)
                    .setColor(EMERALD_ACCENT_ARGB)
                    .setContentTitle(summaryTitle)
                    .setContentText(summaryBody)
                    .setStyle(inbox)
                    .setGroup(GROUP_KEY_REMINDERS)
                    .setGroupSummary(true)
                    .setAutoCancel(true)
                    .setContentIntent(deepLinkPendingIntent(Routes.REMINDERS, REQUEST_CODE_SUMMARY))
                    .build()
                nm.notify(NOTIF_ID_SUMMARY, summaryNotif)
            }

            statePrefs.edit().putString(KEY_LAST_FINGERPRINT, fingerprint).apply()
            NotificationDispatchResult.Posted(count = feed.items.size, isSample = false)
        }

    @SuppressLint("MissingPermission")
    private fun postSampleNotification(resCtx: Context) {
        val nm = NotificationManagerCompat.from(appContext)
        val title = resCtx.getString(R.string.notif_test_sample_title)
        val body = resCtx.getString(R.string.notif_test_sample_body)
        val notif = NotificationCompat.Builder(appContext, DarazaNotificationContract.CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_bell)
            .setColor(EMERALD_ACCENT_ARGB)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(deepLinkPendingIntent(Routes.REMINDERS, REQUEST_CODE_SAMPLE))
            .build()
        nm.notify(NOTIF_ID_SAMPLE, notif)
    }

    private fun formatReminderText(
        resCtx: Context,
        item: CollectionReminder,
        dateFmt: DateTimeFormatter,
    ): Pair<String, String> {
        val owed = CurrencyFormatter.formatInr(item.outstanding.amountInPaise)
        val interest = CurrencyFormatter.formatInr(item.accruedInterest.amountInPaise)
        val dateText = item.triggerDate.format(dateFmt)
        return when (item.kind) {
            ReminderKind.OVERDUE ->
                resCtx.getString(R.string.notif_title_overdue, item.borrowerName) to
                    resCtx.getString(R.string.notif_body_overdue, owed, item.daysDelta)
            ReminderKind.DUE_TODAY ->
                resCtx.getString(R.string.notif_title_due_today, item.borrowerName) to
                    resCtx.getString(R.string.notif_body_due_today, owed)
            ReminderKind.COLLECT_INTEREST_TODAY ->
                resCtx.getString(R.string.notif_title_collect_today, item.borrowerName) to
                    resCtx.getString(R.string.notif_body_collect_today, owed, interest)
            ReminderKind.DUE_SOON ->
                resCtx.getString(R.string.notif_title_due_soon, item.daysDelta, item.borrowerName) to
                    resCtx.getString(R.string.notif_body_due_soon, dateText, owed)
            ReminderKind.UPCOMING_COLLECT_DAY ->
                resCtx.getString(R.string.notif_title_upcoming_collect, item.daysDelta, item.borrowerName) to
                    resCtx.getString(R.string.notif_body_upcoming_collect, dateText, owed)
        }
    }

    private fun localizedContext(language: AppLanguage): Context {
        val locale = language.toLocale()
        val config = Configuration(appContext.resources.configuration).apply { setLocale(locale) }
        return appContext.createConfigurationContext(config)
    }

    private fun updateChannelLanguage(localized: Context) {
        val mgr = appContext.getSystemService(NotificationManager::class.java) ?: return
        val existing = mgr.getNotificationChannel(DarazaNotificationContract.CHANNEL_REMINDERS) ?: return
        existing.name = localized.getString(R.string.notif_channel_name)
        existing.description = localized.getString(R.string.notif_channel_desc)
        mgr.createNotificationChannel(existing)
    }

    private fun reminderBroadcastPendingIntent(extraFlags: Int): PendingIntent {
        val intent = Intent(appContext, ReminderReceiver::class.java).setAction(DarazaNotificationContract.ACTION_CHECK_REMINDERS)
        return PendingIntent.getBroadcast(
            appContext,
            REQUEST_CODE_ALARM,
            intent,
            extraFlags or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun deepLinkPendingIntent(route: String, requestCode: Int): PendingIntent {
        val intent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(DarazaNotificationContract.EXTRA_NAV_ROUTE, route)
        }
        return PendingIntent.getActivity(
            appContext,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        private const val PREFS_NAME = "daraza_notif_state"
        private const val KEY_LAST_FINGERPRINT = "last_fingerprint"
        private const val GROUP_KEY_REMINDERS = "com.daraza.app.REMINDERS"
        private const val MAX_ITEMS_TO_POST = 3
        private const val REQUEST_CODE_ALARM = 4101
        private const val REQUEST_CODE_SUMMARY = 4102
        private const val REQUEST_CODE_SAMPLE = 4103
        private const val REQUEST_CODE_LOAN_BASE = 4200
        private const val NOTIF_ID_SUMMARY = 7001
        private const val NOTIF_ID_SAMPLE = 7002
        private const val NOTIF_ID_ITEM_BASE = 7100
        private const val EMERALD_ACCENT_ARGB = 0xFF10915D.toInt()

        internal fun nextTriggerMillis(clock: Clock, reminderHour: Int): Long {
            val now = ZonedDateTime.now(clock)
            var next = now.withHour(reminderHour.coerceIn(0, 23)).withMinute(0).withSecond(0).withNano(0)
            if (!next.isAfter(now)) next = next.plusDays(1)
            return next.toInstant().toEpochMilli()
        }
    }
}

