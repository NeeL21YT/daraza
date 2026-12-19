package com.daraza.app.feature.loan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.daraza.app.R
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.model.Loan
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.repository.LoanEdit
import com.daraza.app.domain.repository.LoanRepository
import com.daraza.app.domain.repository.PortfolioRepository
import com.daraza.app.domain.validation.LoanValidator
import com.daraza.app.ui.components.FieldMessage
import com.daraza.app.util.AmountInput
import java.time.Clock
import java.time.LocalDate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class LoanEditUiState(
    val isLoading: Boolean = true,
    val notFound: Boolean = false,
    val borrowerName: String = "",
    val status: LoanStatus = LoanStatus.ACTIVE,
    val loanType: LoanType = LoanType.OPEN_ENDED,
    val lendingDate: LocalDate? = null,
    /** True once a repayment or adjustment exists: amount and due date can then no longer change (history stays exact). */
    val termsLocked: Boolean = false,
    val originalPrincipal: Money? = null,
    val originalMaturity: LocalDate? = null,
    val amountText: String = "",
    val amountError: FieldMessage? = null,
    val maturityDate: LocalDate? = null,
    val maturityError: FieldMessage? = null,
    val notes: String = "",
    val showConfirm: Boolean = false,
    val isSaving: Boolean = false,
    val error: String? = null,
    val savedLoanId: String? = null,
) {
    val canEdit: Boolean get() = status != LoanStatus.SETTLED && status != LoanStatus.CANCELLED
    val newPrincipal: Money? get() = AmountInput.parse(amountText)
    /** The money terms (amount or due date) differ from what is stored: needs explicit confirmation. */
    val financialTermsChanged: Boolean
        get() = !termsLocked && (newPrincipal != originalPrincipal || (loanType == LoanType.FIXED_TERM && maturityDate != originalMaturity))
}

sealed interface LoanEditEvent {
    data class AmountChanged(val text: String) : LoanEditEvent
    data class MaturityChanged(val date: LocalDate) : LoanEditEvent
    data class NotesChanged(val text: String) : LoanEditEvent
    data object SaveClicked : LoanEditEvent
    data object ConfirmSave : LoanEditEvent
    data object DismissConfirm : LoanEditEvent
    data object SavedHandled : LoanEditEvent
}

/**
 * Edits a loan's notes and, while no repayment exists, its amount and due date. Anything that changes interest
 * (the rate) is NOT edited here: it goes through the rate-change screen so the old rate stays in force for past dates.
 */
class LoanEditViewModel(
    private val loanId: String,
    private val portfolio: PortfolioRepository,
    private val loans: LoanRepository,
    private val clock: Clock,
) : ViewModel() {
    private val _state = MutableStateFlow(LoanEditUiState())
    val uiState: StateFlow<LoanEditUiState> = _state.asStateFlow()
    private var original: Loan? = null

    init {
        viewModelScope.launch {
            val d = portfolio.observeLoanDetail(loanId, flowOf(LocalDate.now(clock))).first()
            if (d == null) { _state.update { it.copy(isLoading = false, notFound = true) }; return@launch }
            original = d.loan
            _state.update {
                it.copy(
                    isLoading = false, borrowerName = d.borrower.name, status = d.status, loanType = d.loan.loanType, lendingDate = d.loan.lendingDate,
                    termsLocked = d.hasFinancialHistory, originalPrincipal = d.loan.principal, originalMaturity = d.loan.maturityDate,
                    amountText = AmountInput.toFieldText(d.loan.principal), maturityDate = d.loan.maturityDate, notes = d.loan.notes.orEmpty(),
                )
            }
        }
    }

    fun onEvent(e: LoanEditEvent) {
        when (e) {
            is LoanEditEvent.AmountChanged -> _state.update { it.copy(amountText = AmountInput.sanitize(e.text), amountError = null, error = null) }
            is LoanEditEvent.MaturityChanged -> _state.update { it.copy(maturityDate = e.date, maturityError = null, error = null) }
            is LoanEditEvent.NotesChanged -> _state.update { it.copy(notes = e.text) }
            LoanEditEvent.SaveClicked -> validateThenSave()
            LoanEditEvent.ConfirmSave -> save()
            LoanEditEvent.DismissConfirm -> _state.update { if (it.isSaving) it else it.copy(showConfirm = false) }
            LoanEditEvent.SavedHandled -> _state.update { it.copy(savedLoanId = null) }
        }
    }

    private fun validateThenSave() {
        val s = _state.value
        if (s.isSaving || !s.canEdit) return
        if (!s.termsLocked) {
            val p = s.newPrincipal
            val amountError = when {
                p == null -> FieldMessage.Res(R.string.error_amount_required)
                !p.isPositive -> FieldMessage.Res(R.string.error_amount_positive)
                p.amountInPaise > LoanValidator.MAX_PRINCIPAL_PAISE -> FieldMessage.Res(R.string.error_amount_too_large)
                else -> null
            }
            val maturityError = if (s.loanType == LoanType.FIXED_TERM) {
                when {
                    s.maturityDate == null -> FieldMessage.Res(R.string.error_maturity_required)
                    s.lendingDate != null && !s.maturityDate.isAfter(s.lendingDate) -> FieldMessage.Res(R.string.error_maturity_after_lending)
                    else -> null
                }
            } else null
            _state.update { it.copy(amountError = amountError, maturityError = maturityError) }
            if (amountError != null || maturityError != null) return
        }
        if (s.financialTermsChanged) _state.update { it.copy(showConfirm = true) } else save()
    }

    private fun save() {
        val s = _state.value
        val loan = original ?: return
        if (s.isSaving) return
        _state.update { it.copy(isSaving = true, error = null) }
        viewModelScope.launch {
            val principal = if (s.termsLocked) loan.principal else (s.newPrincipal ?: loan.principal)
            val maturity = if (s.termsLocked || s.loanType != LoanType.FIXED_TERM) loan.maturityDate else s.maturityDate
            when (val r = loans.updateLoan(LoanEdit(loanId, loan.version, principal, loan.loanType, maturity, s.notes))) {
                is DomainResult.Success -> { original = r.value; _state.update { it.copy(isSaving = false, showConfirm = false, savedLoanId = r.value.id) } }
                is DomainResult.Failure -> _state.update { it.copy(isSaving = false, showConfirm = false, error = r.error.message) }
            }
        }
    }

    companion object {
        fun factory(loanId: String, portfolio: PortfolioRepository, loans: LoanRepository, clock: Clock) = viewModelFactory {
            initializer { LoanEditViewModel(loanId, portfolio, loans, clock) }
        }
    }
}
