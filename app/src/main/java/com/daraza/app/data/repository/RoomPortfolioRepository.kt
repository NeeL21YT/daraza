package com.daraza.app.data.repository

import com.daraza.app.data.local.DarazaDatabase
import com.daraza.app.data.local.toDomain
import com.daraza.app.domain.finance.PortfolioCalculator
import com.daraza.app.domain.model.ActivityItem
import com.daraza.app.domain.model.LoanDetailView
import com.daraza.app.domain.model.PortfolioView
import com.daraza.app.domain.repository.PortfolioRepository
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/**
 * Live views assembled from Room invalidation flows. Room re-emits whenever a watched table changes, so every screen
 * built on this updates by itself after a repayment, a new loan, an archive or a correction.
 * Valuation runs on [Dispatchers.Default] (not the main thread).
 */
class RoomPortfolioRepository(db: DarazaDatabase) : PortfolioRepository {
    private val borrowers = db.borrowerDao()
    private val loans = db.loanDao()
    private val configs = db.loanInterestConfigurationDao()
    private val repayments = db.repaymentDao()
    private val ledger = db.financialTransactionDao()

    /** All stored loans as pure-domain snapshots, re-emitted when any underlying table changes. */
    private fun snapshots() = combine(loans.observeAll(), configs.observeAll(), repayments.observeAll(), ledger.observeAll()) { l, c, r, t ->
        val cfgByLoan = c.groupBy({ it.loanId }, { it.configuration })
        val repByLoan = r.groupBy { it.loanId }
        val txByLoan = t.groupBy { it.loanId }
        l.map { loan ->
            SnapshotAssembler.assemble(loan, cfgByLoan[loan.id].orEmpty(), repByLoan[loan.id].orEmpty(), txByLoan[loan.id].orEmpty())
        }
    }

    override fun observePortfolio(asOf: Flow<LocalDate>): Flow<PortfolioView> =
        combine(borrowers.observeAll(), snapshots(), asOf, ledger.observeAll(), loans.observeAll()) { b, s, date, transactions, loanRows ->
            val view = PortfolioCalculator.compute(b.map { it.toDomain() }, s, date)
            val names = b.associate { it.id to it.name }
            val loanToBorrower = loanRows.associate { it.id to it.borrowerId }
            val currencies = loanRows.associate { it.id to it.currencyCode }
            view.copy(
                transactions = transactions
                    .asSequence()
                    .sortedByDescending { it.recordedAt }
                    .map { row ->
                        ActivityItem(
                            transaction = row.toDomain(currencies[row.loanId] ?: "INR"),
                            borrowerName = names[loanToBorrower[row.loanId]].orEmpty(),
                        )
                    }
                    .toList(),
            )
        }.flowOn(Dispatchers.Default)

    override fun observeLoanDetail(loanId: String, asOf: Flow<LocalDate>): Flow<LoanDetailView?> =
        combine(borrowers.observeAll(), snapshots(), asOf) { b, s, date ->
            val snapshot = s.firstOrNull { it.loan.id == loanId } ?: return@combine null
            val borrower = b.firstOrNull { it.id == snapshot.loan.borrowerId }?.toDomain() ?: return@combine null
            PortfolioCalculator.loanDetail(snapshot, borrower, date)
        }.flowOn(Dispatchers.Default)

    override fun observeRecentActivity(limit: Int): Flow<List<ActivityItem>> =
        combine(ledger.observeRecent(limit), loans.observeAll(), borrowers.observeAll()) { tx, l, b ->
            val loanToBorrower = l.associate { it.id to it.borrowerId }
            val names = b.associate { it.id to it.name }
            val currency = l.associate { it.id to it.currencyCode }
            tx.map { row ->
                ActivityItem(row.toDomain(currency[row.loanId] ?: "INR"), names[loanToBorrower[row.loanId]].orEmpty())
            }
        }.flowOn(Dispatchers.Default)
}
