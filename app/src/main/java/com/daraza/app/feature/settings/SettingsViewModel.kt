package com.daraza.app.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.daraza.app.domain.model.TextSize
import com.daraza.app.domain.model.ThemeMode
import com.daraza.app.domain.repository.SettingsRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SettingsViewModel(private val repository: SettingsRepository) : ViewModel() {

    val themeMode: StateFlow<ThemeMode> = repository.themeMode
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ThemeMode.Default)

    val textSize: StateFlow<TextSize> = repository.textSize
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TextSize.Default)

    fun onTextSizeSelected(size: TextSize) {
        viewModelScope.launch { repository.setTextSize(size) }
    }

    fun onThemeSelected(mode: ThemeMode) {
        viewModelScope.launch { repository.setThemeMode(mode) }
    }

    companion object {
        fun factory(repository: SettingsRepository) = viewModelFactory {
            initializer { SettingsViewModel(repository) }
        }
    }
}
