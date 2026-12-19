package com.daraza.app.domain.repository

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
}
