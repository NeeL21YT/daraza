package com.daraza.app.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.daraza.app.domain.model.AppLanguage
import com.daraza.app.domain.model.NotificationPreferences
import com.daraza.app.domain.model.TextSize
import com.daraza.app.domain.model.ThemeMode
import com.daraza.app.domain.repository.SettingsRepository
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

class DataStoreSettingsRepository(
    private val dataStore: DataStore<Preferences>,
) : SettingsRepository {

    override val themeMode: Flow<ThemeMode> = dataStore.data
        .catch { error ->
            // A corrupt/unreadable preferences file must not crash startup: use defaults.
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .map { prefs -> ThemeMode.fromStorageValue(prefs[THEME_MODE_KEY]) }
        .distinctUntilChanged()

    override val textSize: Flow<TextSize> = dataStore.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { prefs -> TextSize.fromStorageValue(prefs[TEXT_SIZE_KEY]) }
        .distinctUntilChanged()

    override val appLanguage: Flow<AppLanguage> = dataStore.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { prefs -> AppLanguage.fromStorageValue(prefs[APP_LANGUAGE_KEY]) }
        .distinctUntilChanged()

    override val notificationPreferences: Flow<NotificationPreferences> = dataStore.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { prefs ->
            NotificationPreferences(
                enabled = prefs[NOTIF_ENABLED_KEY] ?: true,
                collectDayEnabled = prefs[NOTIF_COLLECT_DAY_KEY] ?: true,
                overdueEnabled = prefs[NOTIF_OVERDUE_KEY] ?: true,
                dueSoonDays = NotificationPreferences.normalizeDueSoonDays(
                    prefs[NOTIF_DUE_SOON_DAYS_KEY] ?: NotificationPreferences.DEFAULT_DUE_SOON_DAYS,
                ),
                reminderHour = NotificationPreferences.normalizeReminderHour(
                    prefs[NOTIF_HOUR_KEY] ?: NotificationPreferences.DEFAULT_REMINDER_HOUR,
                ),
            )
        }
        .distinctUntilChanged()

    override val onboardingCompleted: Flow<Boolean> = dataStore.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { prefs -> prefs[ONBOARDING_COMPLETED_KEY] ?: false }
        .distinctUntilChanged()

    override suspend fun setTextSize(size: TextSize) {
        dataStore.edit { prefs -> prefs[TEXT_SIZE_KEY] = size.storageValue }
    }

    override suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { prefs -> prefs[THEME_MODE_KEY] = mode.storageValue }
    }

    override suspend fun setAppLanguage(language: AppLanguage) {
        dataStore.edit { prefs -> prefs[APP_LANGUAGE_KEY] = language.storageValue }
    }

    override suspend fun setNotificationPreferences(prefs: NotificationPreferences) {
        dataStore.edit { store ->
            store[NOTIF_ENABLED_KEY] = prefs.enabled
            store[NOTIF_COLLECT_DAY_KEY] = prefs.collectDayEnabled
            store[NOTIF_OVERDUE_KEY] = prefs.overdueEnabled
            store[NOTIF_DUE_SOON_DAYS_KEY] = NotificationPreferences.normalizeDueSoonDays(prefs.dueSoonDays)
            store[NOTIF_HOUR_KEY] = NotificationPreferences.normalizeReminderHour(prefs.reminderHour)
        }
    }

    override suspend fun setOnboardingCompleted(completed: Boolean) {
        dataStore.edit { prefs -> prefs[ONBOARDING_COMPLETED_KEY] = completed }
    }

    private companion object {
        val THEME_MODE_KEY = stringPreferencesKey("theme_mode")
        val TEXT_SIZE_KEY = stringPreferencesKey("text_size")
        val APP_LANGUAGE_KEY = stringPreferencesKey("app_language")
        val NOTIF_ENABLED_KEY = booleanPreferencesKey("notifications_enabled")
        val NOTIF_COLLECT_DAY_KEY = booleanPreferencesKey("notif_collect_day")
        val NOTIF_OVERDUE_KEY = booleanPreferencesKey("notif_overdue")
        val NOTIF_DUE_SOON_DAYS_KEY = intPreferencesKey("notif_due_soon_days")
        val NOTIF_HOUR_KEY = intPreferencesKey("notif_reminder_hour")
        val ONBOARDING_COMPLETED_KEY = booleanPreferencesKey("onboarding_completed")
    }
}
