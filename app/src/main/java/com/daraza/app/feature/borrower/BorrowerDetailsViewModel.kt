package com.daraza.app.feature.borrower

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.model.ActivityItem
import com.daraza.app.domain.model.BorrowerSummary
import com.daraza.app.domain.repository.BorrowerRepository
import com.daraza.app.domain.repository.PortfolioRepository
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

data class BorrowerDetailsUiState(
    val isLoading: Boolean = true,
    val notFound: Boolean = false,
    val summary: BorrowerSummary? = null,
    val transactions: List<ActivityItem> = emptyList(),
    val showArchiveConfirm: Boolean = false,
    val isWorking: Boolean = false,
    val error: String? = null,
)

sealed interface BorrowerDetailsEvent {
    data object ArchiveClicked : BorrowerDetailsEvent
    data object ArchiveConfirmed : BorrowerDetailsEvent
    data object ArchiveDismissed : BorrowerDetailsEvent
    data object RestoreClicked : BorrowerDetailsEvent
    data object ErrorShown : BorrowerDetailsEvent
}

class BorrowerDetailsViewModel(
    portfolio: PortfolioRepository,
    private val borrowers: BorrowerRepository,
    private val borrowerId: String,
    today: Flow<LocalDate>,
) : ViewModel() {

    private data class Local(val showArchiveConfirm: Boolean = false, val isWorking: Boolean = false, val error: String? = null)
    private val local = MutableStateFlow(Local())

    val uiState: StateFlow<BorrowerDetailsUiState> =
        combine(portfolio.observePortfolio(today), local) { view, l ->
            val summary = view.borrowers.firstOrNull { it.borrower.id == borrowerId }
            val loanIds = summary?.loans?.mapTo(hashSetOf()) { it.loan.id }.orEmpty()
            val borrowerTx = if (loanIds.isEmpty()) emptyList() else view.transactions.filter { it.transaction.loanId in loanIds }
            BorrowerDetailsUiState(
                isLoading = false,
                notFound = summary == null,
                summary = summary,
                transactions = borrowerTx,
                showArchiveConfirm = l.showArchiveConfirm,
                isWorking = l.isWorking,
                error = l.error,
            )
        }
            .catch { emit(BorrowerDetailsUiState(isLoading = false, notFound = true)) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BorrowerDetailsUiState())

    fun onEvent(event: BorrowerDetailsEvent) {
        when (event) {
            BorrowerDetailsEvent.ArchiveClicked -> local.update { it.copy(showArchiveConfirm = true) }
            BorrowerDetailsEvent.ArchiveDismissed -> local.update { it.copy(showArchiveConfirm = false) }
            BorrowerDetailsEvent.ArchiveConfirmed -> change { borrowers.archiveBorrower(borrowerId) }
            BorrowerDetailsEvent.RestoreClicked -> change { borrowers.unarchiveBorrower(borrowerId) }
            BorrowerDetailsEvent.ErrorShown -> local.update { it.copy(error = null) }
        }
    }

    private fun change(block: suspend () -> DomainResult<*>) {
        if (local.value.isWorking) return
        local.update { it.copy(isWorking = true) }
        viewModelScope.launch {
            val r = block()
            local.update { it.copy(isWorking = false, showArchiveConfirm = false, error = (r as? DomainResult.Failure)?.error?.message) }
        }
    }

    companion object {
        fun factory(portfolio: PortfolioRepository, borrowers: BorrowerRepository, borrowerId: String, today: Flow<LocalDate>) = viewModelFactory {
            initializer { BorrowerDetailsViewModel(portfolio, borrowers, borrowerId, today) }
        }
    }
}
