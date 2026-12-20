package com.daraza.app.core.common

import com.daraza.app.domain.model.NotificationPreferences

sealed interface NotificationDispatchResult {
    data class Posted(val count: Int, val isSample: Boolean = false) : NotificationDispatchResult
    data object NoDueReminders : NotificationDispatchResult
    data object AlreadySentToday : NotificationDispatchResult
    data object PermissionDenied : NotificationDispatchResult
    data object Disabled : NotificationDispatchResult
}

/**
 * Platform abstraction for scheduling daily reminders and delivering Android system notifications.
 * Real implementation runs on AlarmManager + NotificationManagerCompat; tests use a no-op stub.
 */
interface ReminderNotifier {
    fun ensureChannel()
    fun hasPermission(): Boolean
    fun syncSchedule(prefs: NotificationPreferences)
    suspend fun checkAndNotify(force: Boolean = false, sendSampleIfEmpty: Boolean = false): NotificationDispatchResult
}

