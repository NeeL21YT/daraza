package com.daraza.app.feature.repayment

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.daraza.app.R
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.model.LoanBalance
import com.daraza.app.domain.model.NewRepayment
import com.daraza.app.domain.model.PaymentMethod
import com.daraza.app.domain.model.RepaymentPreview
import com.daraza.app.domain.repository.LoanRepository
import com.daraza.app.domain.repository.PortfolioRepository
import com.daraza.app.domain.repository.RepaymentRepository
import com.daraza.app.ui.components.FieldMessage
import com.daraza.app.util.AmountInput
import java.time.Clock
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class RepaymentMode { RECORD, SETTLE, CORRECT }

data class RepaymentUiState(
    val mode: RepaymentMode = RepaymentMode.RECORD,
    val isLoading: Boolean = true,
    val loadFailed: Boolean = false,
    val borrowerName: String = "",
    val lendingDate: LocalDate? = null,
    val today: LocalDate,
    val amountText: String = "",
    val amountError: FieldMessage? = null,
    val date: LocalDate = today,
    val method: PaymentMethod = PaymentMethod.CASH,
    val reference: String = "",
    val notes: String = "",
    /** Required when correcting a repayment: why the original is being replaced. */
    val reason: String = "",
    val reasonError: FieldMessage? = null,
    /** The loan's balance on the chosen date (shown before an amount is typed). */
    val balanceOnDate: LoanBalance? = null,
    /** What the repayment would do: computed by the Stage 2 engine, never by the UI. */
    val preview: RepaymentPreview? = null,
    val previewError: String? = null,
    val showConfirm: Boolean = false,
    val isSubmitting: Boolean = false,
    val submitError: String? = null,
    val savedRepaymentId: String? = null,
    val savedSettledLoan: Boolean = false,
)

sealed interface RepaymentEvent {
    data class AmountChanged(val text: String) : RepaymentEvent
    data class DateChanged(val date: LocalDate) : RepaymentEvent
    data class MethodChanged(val method: PaymentMethod) : RepaymentEvent
    data class ReferenceChanged(val text: String) : RepaymentEvent
    data class NotesChanged(val text: String) : RepaymentEvent
    data class ReasonChanged(val text: String) : RepaymentEvent
    data object PayFullAmount : RepaymentEvent
    data object ReviewClicked : RepaymentEvent
    data object ConfirmClicked : RepaymentEvent
    data object DismissConfirm : RepaymentEvent
    data object SavedHandled : RepaymentEvent
}

/**
 * Record, settle or correct a repayment. The allocation shown on screen is `RepaymentRepository.previewRepayment`
 * (Stage 2 `RepaymentAllocator` via `LoanOperations`): this class holds form state and never allocates money itself.
 * One `requestId` per screen makes saving idempotent, so a double tap cannot record two repayments.
 */
class RepaymentViewModel(
    private val loanId: String,
    private val mode: RepaymentMode,
    private val replaceRepaymentId: String?,
    private val portfolio: PortfolioRepository,
    private val loans: LoanRepository,
    private val repayments: RepaymentRepository,
    private val clock: Clock,
    private val requestId: String = UUID.randomUUID().toString(),
) : ViewModel() {

    private val _state = MutableStateFlow(RepaymentUiState(mode = mode, today = LocalDate.now(clock)))
    val uiState: StateFlow<RepaymentUiState> = _state.asStateFlow()
    private var previewJob: Job? = null

    init {
        viewModelScope.launch {
            val detail = portfolio.observeLoanDetail(loanId, kotlinx.coroutines.flow.flowOf(LocalDate.now(clock))).first()
            if (detail == null) {
                _state.update { it.copy(isLoading = false, loadFailed = true) }
                return@launch
            }
            _state.update { it.copy(isLoading = false, borrowerName = detail.borrower.name, lendingDate = detail.loan.lendingDate) }
            if (mode == RepaymentMode.CORRECT && replaceRepaymentId != null) {
                val old = (repayments.getRepayments(loanId) as? DomainResult.Success)?.value?.firstOrNull { it.id == replaceRepaymentId }
                if (old == null) {
                    _state.update { it.copy(loadFailed = true) }
                    return@launch
                }
                _state.update {
                    it.copy(
                        amountText = AmountInput.toFieldText(old.amount), date = old.repaymentDate, method = old.paymentMethod,
                        reference = old.reference.orEmpty(), notes = old.notes.orEmpty(),
                    )
                }
            }
            refresh()
        }
    }

    fun onEvent(e: RepaymentEvent) {
        when (e) {
            is RepaymentEvent.AmountChanged -> if (mode != RepaymentMode.SETTLE) {
                _state.update { it.copy(amountText = AmountInput.sanitize(e.text), amountError = null, submitError = null) }
                refresh()
            }
            is RepaymentEvent.DateChanged -> { _state.update { it.copy(date = e.date, submitError = null) }; refresh() }
            is RepaymentEvent.MethodChanged -> _state.update { it.copy(method = e.method) }
            is RepaymentEvent.ReferenceChanged -> _state.update { it.copy(reference = e.text) }
            is RepaymentEvent.NotesChanged -> _state.update { it.copy(notes = e.text) }
            is RepaymentEvent.ReasonChanged -> _state.update { it.copy(reason = e.text, reasonError = null) }
            RepaymentEvent.PayFullAmount -> fillFullAmount()
            RepaymentEvent.ReviewClicked -> review()
            RepaymentEvent.ConfirmClicked -> submit()
            RepaymentEvent.DismissConfirm -> _state.update { if (it.isSubmitting) it else it.copy(showConfirm = false) }
            RepaymentEvent.SavedHandled -> _state.update { it.copy(savedRepaymentId = null) }
        }
    }

    /** Re-reads the balance on the chosen date and re-previews. In settle mode the amount IS the exact balance. */
    private fun refresh() {
        previewJob?.cancel()
        previewJob = viewModelScope.launch {
            val s = _state.value
            val balance = (loans.getLoanBalance(loanId, s.date) as? DomainResult.Success)?.value
            _state.update { it.copy(balanceOnDate = balance) }
            if (mode == RepaymentMode.SETTLE && balance != null) {
                // Exactly the amount owed that day: never typed, never rounded.
                _state.update { it.copy(amountText = AmountInput.toFieldText(balance.totalOutstanding)) }
            }
            val amount = AmountInput.parse(_state.value.amountText)
            if (amount == null || !amount.isPositive) {
                _state.update { it.copy(preview = null, previewError = null) }
                return@launch
            }
            val request = NewRepayment(loanId, amount, s.date, s.method)
            when (val r = repayments.previewRepayment(request, replaceRepaymentId)) {
                is DomainResult.Success -> _state.update { it.copy(preview = r.value, previewError = null) }
                is DomainResult.Failure -> _state.update { it.copy(preview = null, previewError = r.error.message) }
            }
        }
    }

    private fun fillFullAmount() {
        val b = _state.value.balanceOnDate ?: return
        _state.update { it.copy(amountText = AmountInput.toFieldText(b.totalOutstanding), amountError = null) }
        refresh()
    }

    private fun review() {
        val s = _state.value
        if (s.isSubmitting) return
        val amount = AmountInput.parse(s.amountText)
        val amountError = when {
            amount == null -> FieldMessage.Res(R.string.error_amount_required)
            !amount.isPositive -> FieldMessage.Res(R.string.error_amount_positive)
            else -> null
        }
        val reasonError = if (mode == RepaymentMode.CORRECT && s.reason.isBlank()) FieldMessage.Res(R.string.error_reason_required) else null
        _state.update { it.copy(amountError = amountError, reasonError = reasonError) }
        if (amountError != null || reasonError != null) return
        if (s.preview == null) return // the screen already shows why (previewError)
        _state.update { it.copy(showConfirm = true, submitError = null) }
    }

    private fun submit() {
        val s = _state.value
        if (s.isSubmitting) return // repeated taps while saving are ignored
        val amount = AmountInput.parse(s.amountText) ?: return
        val settles = s.preview?.settlesLoan == true
        _state.update { it.copy(isSubmitting = true, submitError = null) }
        viewModelScope.launch {
            val request = NewRepayment(
                loanId = loanId, amount = amount, repaymentDate = s.date, paymentMethod = s.method,
                reference = s.reference, notes = s.notes, id = requestId,
            )
            val result = if (mode == RepaymentMode.CORRECT && replaceRepaymentId != null) {
                repayments.replaceRepayment(replaceRepaymentId, request, s.reason)
            } else {
                repayments.recordRepayment(request)
            }
            when (result) {
                is DomainResult.Success -> _state.update { it.copy(isSubmitting = false, showConfirm = false, savedRepaymentId = result.value.id, savedSettledLoan = settles) }
                is DomainResult.Failure -> _state.update { it.copy(isSubmitting = false, submitError = result.error.message) }
            }
        }
    }

    companion object {
        fun factory(
            loanId: String, mode: RepaymentMode, replaceId: String?, portfolio: PortfolioRepository,
            loans: LoanRepository, repayments: RepaymentRepository, clock: Clock,
        ) = viewModelFactory { initializer { RepaymentViewModel(loanId, mode, replaceId, portfolio, loans, repayments, clock) } }
    }
}
