package com.daraza.app.feature.borrower

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.daraza.app.domain.finance.PortfolioCalculator
import com.daraza.app.domain.model.ActivityItem
import com.daraza.app.domain.model.BorrowerListQuery
import com.daraza.app.domain.model.BorrowerSort
import com.daraza.app.domain.model.BorrowerSummary
import com.daraza.app.domain.model.LoanFilter
import com.daraza.app.domain.model.LoanSummary
import com.daraza.app.domain.model.Money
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

/** The Ledger tab: Borrowers list + full portfolio Transactions timeline. */
data class BorrowerListUiState(
    val isLoading: Boolean = true,
    val hasError: Boolean = false,
    val query: BorrowerListQuery = BorrowerListQuery(),
    val items: List<BorrowerSummary> = emptyList(),
    val transactions: List<ActivityItem> = emptyList(),
    val loansById: Map<String, LoanSummary> = emptyMap(),
    val totalLent: Money = Money.ZERO,
    val totalRepaid: Money = Money.ZERO,
    val totalOutstanding: Money = Money.ZERO,
    val today: LocalDate = LocalDate.now(),
    /** Borrowers that exist at all (active + archived), to tell "no borrowers yet" from "nothing matches". */
    val hasAnyBorrowers: Boolean = false,
    val archivedCount: Int = 0,
    val totalCount: Int = 0,
    val activeCount: Int = 0,
    val overdueCount: Int = 0,
    val settledCount: Int = 0,
)

sealed interface BorrowerListEvent {
    data class SearchChanged(val text: String) : BorrowerListEvent
    data class FilterSelected(val filter: LoanFilter) : BorrowerListEvent
    data class SortSelected(val sort: BorrowerSort) : BorrowerListEvent
    data class ShowArchivedChanged(val show: Boolean) : BorrowerListEvent
}

class BorrowerListViewModel(portfolio: PortfolioRepository, today: Flow<LocalDate>) : ViewModel() {
    private val query = MutableStateFlow(BorrowerListQuery())

    val uiState: StateFlow<BorrowerListUiState> =
        combine(portfolio.observePortfolio(today), query, today) { view, q, currentDay ->
            val unarchived = view.borrowers.filter { !it.borrower.isArchived }
            BorrowerListUiState(
                isLoading = false,
                query = q,
                items = PortfolioCalculator.filterBorrowers(view.borrowers, q),
                transactions = view.transactions,
                loansById = view.loans.associateBy { it.loan.id },
                totalLent = view.summary.totalLent,
                totalRepaid = view.summary.totalRepaymentsReceived,
                totalOutstanding = view.summary.totalOutstanding,
                today = currentDay,
                hasAnyBorrowers = view.borrowers.isNotEmpty(),
                archivedCount = view.borrowers.count { it.borrower.isArchived },
                totalCount = unarchived.size,
                activeCount = unarchived.count { it.openLoanCount > 0 },
                overdueCount = unarchived.count { it.hasOverdue },
                settledCount = unarchived.count { it.openLoanCount == 0 && it.settledLoanCount > 0 },
            )
        }
            .catch { emit(BorrowerListUiState(isLoading = false, hasError = true)) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BorrowerListUiState())

    fun onEvent(event: BorrowerListEvent) = when (event) {
        is BorrowerListEvent.SearchChanged -> query.update { it.copy(search = event.text) }
        is BorrowerListEvent.FilterSelected -> query.update { it.copy(loanFilter = event.filter) }
        is BorrowerListEvent.SortSelected -> query.update { it.copy(sort = event.sort) }
        is BorrowerListEvent.ShowArchivedChanged -> query.update { it.copy(showArchived = event.show) }
    }

    companion object {
        fun factory(portfolio: PortfolioRepository, today: Flow<LocalDate>) = viewModelFactory {
            initializer { BorrowerListViewModel(portfolio, today) }
        }
    }
}
