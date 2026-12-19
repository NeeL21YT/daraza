package com.daraza.app.feature.borrower

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.daraza.app.R
import com.daraza.app.domain.error.DomainError
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.model.NewBorrower
import com.daraza.app.domain.repository.BorrowerRepository
import com.daraza.app.domain.validation.BorrowerValidator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class BorrowerFormUiState(
    val isEdit: Boolean = false,
    val isLoading: Boolean = false,
    val loadFailed: Boolean = false,
    val name: String = "",
    val phone: String = "",
    val email: String = "",
    val address: String = "",
    val notes: String = "",
    @StringRes val nameError: Int? = null,
    @StringRes val phoneError: Int? = null,
    @StringRes val emailError: Int? = null,
    val isSaving: Boolean = false,
    val saveError: String? = null,
    /** Set once saved; the screen navigates on it and calls [BorrowerFormViewModel.onSavedHandled]. */
    val savedBorrowerId: String? = null,
)

sealed interface BorrowerFormEvent {
    data class NameChanged(val value: String) : BorrowerFormEvent
    data class PhoneChanged(val value: String) : BorrowerFormEvent
    data class EmailChanged(val value: String) : BorrowerFormEvent
    data class AddressChanged(val value: String) : BorrowerFormEvent
    data class NotesChanged(val value: String) : BorrowerFormEvent
    data object Save : BorrowerFormEvent
}

/** Add (borrowerId == null) or edit a borrower. Name is the only required field; duplicate names are fine. */
class BorrowerFormViewModel(
    private val repository: BorrowerRepository,
    private val borrowerId: String?,
) : ViewModel() {

    private val _state = MutableStateFlow(BorrowerFormUiState(isEdit = borrowerId != null, isLoading = borrowerId != null))
    val uiState: StateFlow<BorrowerFormUiState> = _state.asStateFlow()

    init {
        if (borrowerId != null) {
            viewModelScope.launch {
                when (val r = repository.getBorrower(borrowerId)) {
                    is DomainResult.Success -> _state.update {
                        it.copy(
                            isLoading = false, name = r.value.name, phone = r.value.phoneNumber.orEmpty(), email = r.value.email.orEmpty(),
                            address = r.value.address.orEmpty(), notes = r.value.notes.orEmpty(),
                        )
                    }
                    is DomainResult.Failure -> _state.update { it.copy(isLoading = false, loadFailed = true) }
                }
            }
        }
    }

    fun onEvent(event: BorrowerFormEvent) {
        when (event) {
            is BorrowerFormEvent.NameChanged -> _state.update { it.copy(name = event.value, nameError = null, saveError = null) }
            is BorrowerFormEvent.PhoneChanged -> _state.update { it.copy(phone = event.value, phoneError = null, saveError = null) }
            is BorrowerFormEvent.EmailChanged -> _state.update { it.copy(email = event.value, emailError = null, saveError = null) }
            is BorrowerFormEvent.AddressChanged -> _state.update { it.copy(address = event.value) }
            is BorrowerFormEvent.NotesChanged -> _state.update { it.copy(notes = event.value) }
            BorrowerFormEvent.Save -> save()
        }
    }

    fun onSavedHandled() = _state.update { it.copy(savedBorrowerId = null) }

    private fun save() {
        val s = _state.value
        if (s.isSaving) return // a second tap while saving is ignored
        val input = NewBorrower(s.name, s.phone, s.email, s.address, s.notes)
        // Validate first (pure) so errors appear instantly under the right field.
        when (val v = BorrowerValidator.validate(input)) {
            is DomainResult.Failure -> { applyError(v.error); return }
            is DomainResult.Success -> Unit
        }
        _state.update { it.copy(isSaving = true, saveError = null) }
        viewModelScope.launch {
            val result = if (borrowerId == null) repository.createBorrower(input) else repository.updateBorrower(borrowerId, input)
            when (result) {
                is DomainResult.Success -> _state.update { it.copy(isSaving = false, savedBorrowerId = result.value.id) }
                is DomainResult.Failure -> { _state.update { it.copy(isSaving = false) }; applyError(result.error) }
            }
        }
    }

    private fun applyError(error: DomainError) {
        _state.update {
            if (error is DomainError.InvalidBorrower) {
                when (error.field) {
                    BorrowerValidator.FIELD_NAME -> it.copy(nameError = if (it.name.trim().isEmpty()) R.string.error_name_required else R.string.error_name_too_long)
                    BorrowerValidator.FIELD_PHONE -> it.copy(phoneError = R.string.error_phone_invalid)
                    BorrowerValidator.FIELD_EMAIL -> it.copy(emailError = R.string.error_email_invalid)
                    else -> it.copy(saveError = error.message)
                }
            } else {
                it.copy(saveError = error.message)
            }
        }
    }

    companion object {
        fun factory(repository: BorrowerRepository, borrowerId: String?) = viewModelFactory {
            initializer { BorrowerFormViewModel(repository, borrowerId) }
        }
    }
}
