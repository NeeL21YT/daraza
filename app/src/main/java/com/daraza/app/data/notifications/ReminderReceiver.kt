package com.daraza.app.data.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.daraza.app.DarazaApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Receives daily reminder alarms and system boot/time broadcasts to re-arm the reminder schedule
 * and evaluate due/collect-day notifications offline.
 */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action !in ALLOWED_ACTIONS) return

        val app = context.applicationContext as? DarazaApplication ?: return
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                withTimeoutOrNull(8_000) {
                    val container = app.container
                    val prefs = container.settingsRepository.notificationPreferences.first()
                    container.reminderNotifier.syncSchedule(prefs)
                    if (action == DarazaNotificationContract.ACTION_CHECK_REMINDERS && prefs.enabled) {
                        container.reminderNotifier.checkAndNotify(force = false, sendSampleIfEmpty = false)
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private companion object {
        val ALLOWED_ACTIONS = setOf(
            DarazaNotificationContract.ACTION_CHECK_REMINDERS,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
        )
    }
}

