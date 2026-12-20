package com.daraza.app.domain.repository

import com.daraza.app.domain.model.AppLanguage
import com.daraza.app.domain.model.NotificationPreferences
import com.daraza.app.domain.model.TextSize
import com.daraza.app.domain.model.ThemeMode
import kotlinx.coroutines.flow.Flow

interface SettingsRepository {
    /** Emits the saved theme preference, and again whenever it changes. */
    val themeMode: Flow<ThemeMode>

    suspend fun setThemeMode(mode: ThemeMode)

    /** Emits the saved text size, and again whenever it changes. */
    val textSize: Flow<TextSize>

    suspend fun setTextSize(size: TextSize)

    /** Emits the saved app interface language, defaulting to [AppLanguage.ENGLISH]. */
    val appLanguage: Flow<AppLanguage>

    suspend fun setAppLanguage(language: AppLanguage)

    /** Emits notification & collection reminder preferences. */
    val notificationPreferences: Flow<NotificationPreferences>

    suspend fun setNotificationPreferences(prefs: NotificationPreferences)

    /** False on a fresh install; true once the first-run onboarding has been finished. */
    val onboardingCompleted: Flow<Boolean>

    suspend fun setOnboardingCompleted(completed: Boolean)
}
