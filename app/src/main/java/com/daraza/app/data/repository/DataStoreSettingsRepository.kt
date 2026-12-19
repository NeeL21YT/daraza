package com.daraza.app.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.daraza.app.domain.model.AppLanguage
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

    override suspend fun setTextSize(size: TextSize) {
        dataStore.edit { prefs -> prefs[TEXT_SIZE_KEY] = size.storageValue }
    }

    override suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { prefs -> prefs[THEME_MODE_KEY] = mode.storageValue }
    }

    override suspend fun setAppLanguage(language: AppLanguage) {
        dataStore.edit { prefs -> prefs[APP_LANGUAGE_KEY] = language.storageValue }
    }

    private companion object {
        val THEME_MODE_KEY = stringPreferencesKey("theme_mode")
        val TEXT_SIZE_KEY = stringPreferencesKey("text_size")
        val APP_LANGUAGE_KEY = stringPreferencesKey("app_language")
    }
}
