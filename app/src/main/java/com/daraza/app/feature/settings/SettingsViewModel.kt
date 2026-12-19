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

class SettingsViewModel(private val repository: SettingsRepository, private val ai: com.daraza.app.ai.AiServices? = null) : ViewModel() {

    /** Status of each AI provider, for the Settings summary. */
    val aiStatuses: StateFlow<Map<com.daraza.app.ai.provider.ProviderId, com.daraza.app.ai.provider.ProviderStatus>> =
        (ai?.let { svc -> kotlinx.coroutines.flow.combine(svc.settings.settings, svc.credentials.observePresent()) { s, _ -> com.daraza.app.ai.provider.ProviderId.entries.associateWith { svc.status(it, s) } } }
            ?: kotlinx.coroutines.flow.flowOf(emptyMap()))
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val pinSet: StateFlow<Boolean> = (ai?.let { svc -> kotlinx.coroutines.flow.flow { while (true) { emit(svc.pin.isSet()); kotlinx.coroutines.delay(1_500) } } } ?: kotlinx.coroutines.flow.flowOf(false))
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)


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
        fun factory(repository: SettingsRepository, ai: com.daraza.app.ai.AiServices? = null) = viewModelFactory {
            initializer { SettingsViewModel(repository, ai) }
        }
    }
}
