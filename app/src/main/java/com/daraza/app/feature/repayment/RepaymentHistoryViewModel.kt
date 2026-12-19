package com.daraza.app.feature.repayment

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.daraza.app.R
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.Repayment
import com.daraza.app.domain.repository.PortfolioRepository
import com.daraza.app.domain.repository.RepaymentRepository
import com.daraza.app.ui.components.FieldMessage
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class RepaymentHistoryUiState(
    val isLoading: Boolean = true,
    val borrowerName: String = "",
    val loanStatus: LoanStatus? = null,
    /** Newest first. Reversed repayments stay in the list, clearly marked: history is never hidden or deleted. */
    val repayments: List<Repayment> = emptyList(),
    /** The only repayment that may be corrected right now (the most recent active one). */
    val latestActiveId: String? = null,
    val selected: Repayment? = null,
    val showReverse: Boolean = false,
    val reason: String = "",
    val reasonError: FieldMessage? = null,
    val isWorking: Boolean = false,
    val error: String? = null,
)

sealed interface RepaymentHistoryEvent {
    data class Open(val repayment: Repayment) : RepaymentHistoryEvent
    data object CloseDetail : RepaymentHistoryEvent
    data object ReverseClicked : RepaymentHistoryEvent
    data class ReasonChanged(val text: String) : RepaymentHistoryEvent
    data object ConfirmReverse : RepaymentHistoryEvent
    data object DismissReverse : RepaymentHistoryEvent
    data object ErrorShown : RepaymentHistoryEvent
}

class RepaymentHistoryViewModel(
    portfolio: PortfolioRepository,
    private val repayments: RepaymentRepository,
    loanId: String,
    today: Flow<LocalDate>,
) : ViewModel() {

    private data class Local(
        val selectedId: String? = null, val showReverse: Boolean = false, val reason: String = "",
        val reasonError: FieldMessage? = null, val isWorking: Boolean = false, val error: String? = null,
    )
    private val local = MutableStateFlow(Local())

    val uiState: StateFlow<RepaymentHistoryUiState> =
        combine(repayments.observeRepayments(loanId), portfolio.observeLoanDetail(loanId, today), local) { list, detail, l ->
            val ordered = list.sortedWith(compareByDescending<Repayment> { it.repaymentDate }.thenByDescending { it.createdAt })
            RepaymentHistoryUiState(
                isLoading = false,
                borrowerName = detail?.borrower?.name.orEmpty(),
                loanStatus = detail?.status,
                repayments = ordered,
                latestActiveId = list.filter { !it.isReversed }.maxWithOrNull(compareBy<Repayment> { it.repaymentDate }.thenBy { it.createdAt })?.id,
                selected = ordered.firstOrNull { it.id == l.selectedId },
                showReverse = l.showReverse, reason = l.reason, reasonError = l.reasonError, isWorking = l.isWorking, error = l.error,
            )
        }
            .catch { emit(RepaymentHistoryUiState(isLoading = false, error = null)) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RepaymentHistoryUiState())

    fun onEvent(e: RepaymentHistoryEvent) {
        when (e) {
            is RepaymentHistoryEvent.Open -> local.update { it.copy(selectedId = e.repayment.id) }
            RepaymentHistoryEvent.CloseDetail -> local.update { it.copy(selectedId = null, showReverse = false, reason = "", reasonError = null) }
            RepaymentHistoryEvent.ReverseClicked -> local.update { it.copy(showReverse = true) }
            is RepaymentHistoryEvent.ReasonChanged -> local.update { it.copy(reason = e.text, reasonError = null) }
            RepaymentHistoryEvent.DismissReverse -> local.update { if (it.isWorking) it else it.copy(showReverse = false, reason = "", reasonError = null) }
            RepaymentHistoryEvent.ConfirmReverse -> reverse()
            RepaymentHistoryEvent.ErrorShown -> local.update { it.copy(error = null) }
        }
    }

    private fun reverse() {
        val l = local.value
        val id = l.selectedId ?: return
        if (l.isWorking) return
        if (l.reason.isBlank()) { local.update { it.copy(reasonError = FieldMessage.Res(R.string.error_reason_required)) }; return }
        local.update { it.copy(isWorking = true) }
        viewModelScope.launch {
            val r = repayments.reverseRepayment(id, l.reason)
            local.update {
                if (r is DomainResult.Success) Local() else it.copy(isWorking = false, error = (r as DomainResult.Failure).error.message)
            }
        }
    }

    companion object {
        fun factory(portfolio: PortfolioRepository, repayments: RepaymentRepository, loanId: String, today: Flow<LocalDate>) = viewModelFactory {
            initializer { RepaymentHistoryViewModel(portfolio, repayments, loanId, today) }
        }
    }
}
