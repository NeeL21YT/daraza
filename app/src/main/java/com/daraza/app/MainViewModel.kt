package com.daraza.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.daraza.app.domain.model.AppLanguage
import com.daraza.app.domain.model.TextSize
import com.daraza.app.domain.model.ThemeMode
import com.daraza.app.domain.repository.SettingsRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** Everything that changes how the whole app looks. */
data class Appearance(
    val themeMode: ThemeMode,
    val textSize: TextSize,
    val appLanguage: AppLanguage = AppLanguage.Default,
)

/**
 * Activity-level state. Owns the one authoritative stream of appearance preferences
 * (theme + text size + app language) that drives the whole UI; screens never interpret them themselves.
 */
class MainViewModel(settings: SettingsRepository) : ViewModel() {

    /** `null` until the saved preferences have loaded (the splash screen is held until then). */
    val appearance: StateFlow<Appearance?> =
        combine(settings.themeMode, settings.textSize, settings.appLanguage) { theme, size, language ->
            Appearance(theme, size, language)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** `null` until the saved first-run flag has loaded (the splash is held until then). */
    val onboardingCompleted: StateFlow<Boolean?> =
        settings.onboardingCompleted.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    companion object {
        fun factory(settings: SettingsRepository) = viewModelFactory {
            initializer { MainViewModel(settings) }
        }
    }
}
