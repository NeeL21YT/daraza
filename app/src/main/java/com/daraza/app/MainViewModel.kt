package com.daraza.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.daraza.app.domain.model.TextSize
import com.daraza.app.domain.model.ThemeMode
import com.daraza.app.domain.repository.SettingsRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** Everything that changes how the whole app looks. */
data class Appearance(val themeMode: ThemeMode, val textSize: TextSize)

/**
 * Activity-level state. Owns the one authoritative stream of appearance preferences
 * (theme + text size) that drives the whole UI; screens never interpret them themselves.
 */
class MainViewModel(settings: SettingsRepository) : ViewModel() {

    /** `null` until the saved preferences have loaded (the splash screen is held until then). */
    val appearance: StateFlow<Appearance?> =
        combine(settings.themeMode, settings.textSize) { theme, size -> Appearance(theme, size) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    companion object {
        fun factory(settings: SettingsRepository) = viewModelFactory {
            initializer { MainViewModel(settings) }
        }
    }
}
