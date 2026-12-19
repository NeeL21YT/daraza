package com.daraza.app.feature.ai

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.daraza.app.ai.AiServices
import com.daraza.app.ai.provider.AiError
import com.daraza.app.ai.provider.AiSettings
import com.daraza.app.ai.provider.ConnectionResult
import com.daraza.app.ai.provider.GeminiModels
import com.daraza.app.ai.provider.ProviderId
import com.daraza.app.ai.provider.ProviderStatus
import com.daraza.app.ai.security.BiometricOutcome
import com.daraza.app.ai.security.CredentialLoad
import com.daraza.app.ai.security.KeyProblem
import com.daraza.app.ai.security.PinCheck
import com.daraza.app.ai.security.RevealResult
import com.daraza.app.ai.security.SaveResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Things the user can do with a saved key that need proof it is really them. */
enum class SensitiveAction { REVEAL, COPY, REPLACE, DELETE }

sealed interface AuthState {
    data object None : AuthState
    /** The system prompt (fingerprint, other biometrics or the screen lock) should be shown. */
    data class Device(val action: SensitiveAction) : AuthState
    /** The Daraza PIN is being asked for. [error] is shown after a wrong try or while locked. */
    data class Pin(val action: SensitiveAction, val attemptsLeft: Int? = null, val lockedSeconds: Long? = null) : AuthState
    /** Neither a screen lock/biometric nor a Daraza PIN exists, so a key cannot be shown safely. */
    data object NoMethod : AuthState
}

sealed interface ProviderMessage {
    data object KeySaved : ProviderMessage
    data class KeyRejected(val problem: KeyProblem) : ProviderMessage
    data object StorageFailed : ProviderMessage
    data object KeyDeleted : ProviderMessage
    data object Copied : ProviderMessage
    data object TestPassed : ProviderMessage
    data class TestFailed(val error: AiError) : ProviderMessage
    data object ModelSaved : ProviderMessage
    data object ModelInvalid : ProviderMessage
    data object KeyUnrecoverable : ProviderMessage
}

data class ProviderUiState(
    val provider: ProviderId,
    val loaded: Boolean = false,
    val status: ProviderStatus = ProviderStatus.NOT_CONFIGURED,
    val testedAtMillis: Long? = null,
    val hasKey: Boolean = false,
    val masked: String? = null,
    val model: String = GeminiModels.DEFAULT,
    val fallbackEnabled: Boolean = true,
    val testing: Boolean = false,
    val saving: Boolean = false,
    val pinSet: Boolean = false,
    /** Non-null ONLY while a key is deliberately on screen; cleared by a timer, by leaving the screen and by Hide. */
    val revealedKey: String? = null,
    val auth: AuthState = AuthState.None,
    /** Set once the user has authenticated for REPLACE or DELETE; the screen then opens the matching dialog. */
    val unlocked: SensitiveAction? = null,
    val message: ProviderMessage? = null,
)

sealed interface ProviderEffect { data class CopyKey(val key: String) : ProviderEffect }

class ProviderSettingsViewModel(private val provider: ProviderId, private val ai: AiServices) : ViewModel() {
    private val _state = MutableStateFlow(ProviderUiState(provider))
    val state: StateFlow<ProviderUiState> = _state.asStateFlow()
    private val effects = Channel<ProviderEffect>(Channel.BUFFERED)
    val effectFlow = effects.receiveAsFlow()
    private var hideJob: Job? = null

    init {
        viewModelScope.launch {
            combine(ai.settings.settings, ai.credentials.observePresent()) { s, _ -> s }.collect { refresh(it) }
        }
    }

    private suspend fun refresh(s: AiSettings) {
        val status = ai.status(provider, s)
        val masked = if (status == ProviderStatus.NOT_CONFIGURED || status == ProviderStatus.KEY_UNRECOVERABLE) null else ai.credentials.maskedPreview(provider)
        _state.update {
            it.copy(
                loaded = true, status = status, testedAtMillis = s.state(provider).testedAtMillis, hasKey = masked != null || status == ProviderStatus.KEY_UNRECOVERABLE,
                masked = masked, model = s.geminiModel, fallbackEnabled = s.geminiFallbackEnabled, pinSet = ai.pin.isSet(),
                revealedKey = if (masked == null) null else it.revealedKey,
            )
        }
    }

    fun consumeMessage() = _state.update { it.copy(message = null) }

    // ------------------------------------------------------------------ keys

    fun saveKey(raw: String) {
        if (_state.value.saving) return
        viewModelScope.launch {
            _state.update { it.copy(saving = true) }
            val r = ai.saveKey(provider, raw)
            hide()
            _state.update { it.copy(saving = false, unlocked = null, message = when (r) {
                SaveResult.Saved -> ProviderMessage.KeySaved
                is SaveResult.Rejected -> ProviderMessage.KeyRejected(r.reason)
                SaveResult.StorageFailed -> ProviderMessage.StorageFailed
            }) }
            refresh(ai.settings.current())
        }
    }

    fun deleteKey() {
        viewModelScope.launch {
            hide()
            ai.deleteKey(provider)
            _state.update { it.copy(unlocked = null, message = ProviderMessage.KeyDeleted) }
            refresh(ai.settings.current())
        }
    }

    fun testConnection() {
        if (_state.value.testing) return
        viewModelScope.launch {
            _state.update { it.copy(testing = true) }
            val r = ai.testConnection(provider)
            _state.update { it.copy(testing = false, message = if (r is ConnectionResult.Failed) ProviderMessage.TestFailed(r.error) else ProviderMessage.TestPassed) }
        }
    }

    fun setModel(model: String) {
        val m = model.trim()
        if (!GeminiModels.isValidId(m)) { _state.update { it.copy(message = ProviderMessage.ModelInvalid) }; return }
        viewModelScope.launch {
            ai.settings.setGeminiModel(m)
            // A different model has not been tested: do not keep claiming "Connected".
            if (_state.value.status == ProviderStatus.CONNECTED) ai.settings.setStatus(provider, ProviderStatus.CONFIGURED)
            _state.update { it.copy(message = ProviderMessage.ModelSaved) }
        }
    }

    fun setFallbackEnabled(enabled: Boolean) {
        viewModelScope.launch { ai.settings.setGeminiFallbackEnabled(enabled) }
    }

    // ------------------------------------------------------------------ authentication gate

    fun request(action: SensitiveAction) {
        viewModelScope.launch {
            val s = _state.value
            if (!s.hasKey) return@launch
            val device = ai.deviceAuth.isAvailable()
            val pin = ai.pin.isSet()
            _state.update {
                it.copy(
                    pinSet = pin,
                    auth = when {
                        device -> AuthState.Device(action)
                        pin -> AuthState.Pin(action, lockedSeconds = ai.pin.lockoutRemainingSeconds().takeIf { l -> l > 0 })
                        // Nothing to authenticate with: showing or copying a key is refused; replacing or deleting needs no secret to protect.
                        action == SensitiveAction.REPLACE || action == SensitiveAction.DELETE -> AuthState.None
                        else -> AuthState.NoMethod
                    },
                    unlocked = if (!device && !pin && (action == SensitiveAction.REPLACE || action == SensitiveAction.DELETE)) action else it.unlocked,
                )
            }
        }
    }

    fun dismissAuth() = _state.update { it.copy(auth = AuthState.None) }
    fun dismissUnlocked() = _state.update { it.copy(unlocked = null) }

    fun onDeviceAuthResult(outcome: BiometricOutcome) {
        val auth = _state.value.auth as? AuthState.Device ?: return
        viewModelScope.launch {
            when (outcome) {
                BiometricOutcome.Success -> complete(auth.action, ai.reveal.revealWithDeviceAuth(provider, outcome))
                BiometricOutcome.Cancelled -> _state.update { it.copy(auth = AuthState.None) }
                // Anything else: the Daraza PIN is the alternative, if one exists.
                else -> if (ai.pin.isSet()) _state.update { it.copy(auth = AuthState.Pin(auth.action, lockedSeconds = ai.pin.lockoutRemainingSeconds().takeIf { l -> l > 0 })) }
                else _state.update { it.copy(auth = AuthState.NoMethod) }
            }
        }
    }

    fun usePinInstead() {
        val auth = _state.value.auth
        val action = (auth as? AuthState.Device)?.action ?: return
        viewModelScope.launch {
            if (ai.pin.isSet()) _state.update { it.copy(auth = AuthState.Pin(action, lockedSeconds = ai.pin.lockoutRemainingSeconds().takeIf { l -> l > 0 })) }
        }
    }

    fun submitPin(pin: String) {
        val auth = _state.value.auth as? AuthState.Pin ?: return
        viewModelScope.launch {
            when (val r = ai.reveal.revealWithPin(provider, pin)) {
                is RevealResult.WrongPin -> _state.update { it.copy(auth = auth.copy(attemptsLeft = r.attemptsLeft, lockedSeconds = null)) }
                is RevealResult.PinLockedOut -> _state.update { it.copy(auth = auth.copy(attemptsLeft = null, lockedSeconds = r.remainingSeconds)) }
                RevealResult.NoPinSet -> _state.update { it.copy(auth = AuthState.NoMethod) }
                else -> complete(auth.action, r)
            }
        }
    }

    private fun complete(action: SensitiveAction, r: RevealResult) {
        when (r) {
            is RevealResult.Revealed -> when (action) {
                SensitiveAction.REVEAL -> { _state.update { it.copy(auth = AuthState.None, revealedKey = r.key) }; scheduleHide() }
                SensitiveAction.COPY -> { effects.trySend(ProviderEffect.CopyKey(r.key)); _state.update { it.copy(auth = AuthState.None, message = ProviderMessage.Copied) } }
                SensitiveAction.REPLACE, SensitiveAction.DELETE -> _state.update { it.copy(auth = AuthState.None, unlocked = action) }
            }
            RevealResult.Unrecoverable -> _state.update { it.copy(auth = AuthState.None, message = ProviderMessage.KeyUnrecoverable, unlocked = if (action == SensitiveAction.REPLACE || action == SensitiveAction.DELETE) action else null) }
            RevealResult.NothingStored -> _state.update { it.copy(auth = AuthState.None) }
            else -> _state.update { it.copy(auth = AuthState.None) }
        }
    }

    // ------------------------------------------------------------------ masking again

    private fun scheduleHide() {
        hideJob?.cancel()
        hideJob = viewModelScope.launch { delay(REVEAL_MILLIS); hide() }
    }

    fun hide() {
        hideJob?.cancel()
        _state.update { it.copy(revealedKey = null) }
    }

    /** Leaving the screen (or the app) always masks the key again. */
    fun onScreenStopped() { hide(); dismissAuth() }

    override fun onCleared() { hideJob?.cancel() }

    companion object {
        const val REVEAL_MILLIS = 30_000L
        fun factory(provider: ProviderId, ai: AiServices) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = ProviderSettingsViewModel(provider, ai) as T
        }
    }
}
