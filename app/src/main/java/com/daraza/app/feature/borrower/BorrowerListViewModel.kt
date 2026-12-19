package com.daraza.app.feature.borrower

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.daraza.app.domain.finance.PortfolioCalculator
import com.daraza.app.domain.model.BorrowerListQuery
import com.daraza.app.domain.model.BorrowerSort
import com.daraza.app.domain.model.BorrowerSummary
import com.daraza.app.domain.model.LoanFilter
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

/** The Ledger tab: every borrower with their live outstanding balance. */
data class BorrowerListUiState(
    val isLoading: Boolean = true,
    val hasError: Boolean = false,
    val query: BorrowerListQuery = BorrowerListQuery(),
    val items: List<BorrowerSummary> = emptyList(),
    /** Borrowers that exist at all (active + archived), to tell "no borrowers yet" from "nothing matches". */
    val hasAnyBorrowers: Boolean = false,
    val archivedCount: Int = 0,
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
        combine(portfolio.observePortfolio(today), query) { view, q ->
            BorrowerListUiState(
                isLoading = false,
                query = q,
                items = PortfolioCalculator.filterBorrowers(view.borrowers, q),
                hasAnyBorrowers = view.borrowers.isNotEmpty(),
                archivedCount = view.borrowers.count { it.borrower.isArchived },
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
