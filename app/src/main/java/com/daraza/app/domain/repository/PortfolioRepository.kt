package com.daraza.app.domain.repository

import com.daraza.app.domain.model.ActivityItem
import com.daraza.app.domain.model.LoanDetailView
import com.daraza.app.domain.model.PortfolioView
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow

/**
 * Live, read-only views over all lending data. Every balance in these views is produced by `LoanBalanceCalculator`
 * (via `PortfolioCalculator`); the flows re-emit automatically whenever any loan, repayment, rate or ledger row changes,
 * and whenever [asOf] changes (e.g. a new day).
 */
interface PortfolioRepository {
    /** All borrowers (including archived) with their loans valued on each emitted date. */
    fun observePortfolio(asOf: Flow<LocalDate>): Flow<PortfolioView>

    /** One loan fully valued, or null if the loan (or its borrower) does not exist. */
    fun observeLoanDetail(loanId: String, asOf: Flow<LocalDate>): Flow<LoanDetailView?>

    /** The most recent meaningful ledger entries (loans, repayments, settlements, rate changes, corrections), newest first. */
    fun observeRecentActivity(limit: Int): Flow<List<ActivityItem>>
}
