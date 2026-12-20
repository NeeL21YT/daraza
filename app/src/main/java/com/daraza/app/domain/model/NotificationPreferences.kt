package com.daraza.app.domain.model

/**
 * User preferences governing local collection, collect-day and overdue notifications.
 * Every alert is evaluated locally on the device using the financial engine.
 */
data class NotificationPreferences(
    val enabled: Boolean = true,
    val collectDayEnabled: Boolean = true,
    val overdueEnabled: Boolean = true,
    val dueSoonDays: Int = DEFAULT_DUE_SOON_DAYS,
    val reminderHour: Int = DEFAULT_REMINDER_HOUR,
) {
    companion object {
        const val DEFAULT_DUE_SOON_DAYS = 3
        const val DEFAULT_REMINDER_HOUR = 9
        val DUE_SOON_OPTIONS = listOf(0, 1, 3, 7)
        val REMINDER_HOUR_OPTIONS = listOf(8, 9, 10, 18)

        fun normalizeDueSoonDays(days: Int): Int =
            if (days in DUE_SOON_OPTIONS) days else DEFAULT_DUE_SOON_DAYS

        fun normalizeReminderHour(hour: Int): Int =
            if (hour in 0..23) hour else DEFAULT_REMINDER_HOUR
    }
}

