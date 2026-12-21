package com.daraza.app.ai

import com.daraza.app.ai.action.LedgerGateway
import com.daraza.app.domain.IdGenerator
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.error.asFailure
import com.daraza.app.domain.error.asSuccess
import com.daraza.app.domain.finance.LoanBalanceCalculator
import com.daraza.app.domain.finance.LoanOperations
import com.daraza.app.domain.finance.LoanSnapshot
import com.daraza.app.domain.finance.PortfolioCalculator
import com.daraza.app.domain.model.Borrower
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.InterestPrincipalBasis
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanBalance
import com.daraza.app.domain.model.LoanDetailView
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.NewRepayment
import com.daraza.app.domain.model.PortfolioView
import com.daraza.app.domain.model.Repayment
import com.daraza.app.domain.model.RepaymentPreview
import com.daraza.app.domain.model.RepaymentSimulation
import com.daraza.app.finance.Fx
import java.time.LocalDate

/** A ledger built from real engine objects, so assistant tests exercise the real Stage 2 maths with no database. */
class FakeLedger(override val today: LocalDate = LocalDate.parse("2027-03-01")) : LedgerGateway {
    val borrowers = mutableListOf<Borrower>()
    val snapshots = mutableListOf<LoanSnapshot>()

    fun borrower(id: String, name: String, phone: String? = null, archived: Boolean = false): Borrower =
        Borrower(id, name, phone, null, null, null, Fx.T0, Fx.T0, archived).also { borrowers += it }

    /** Adds a loan of [rupees] to [borrowerId], simple interest [rate]% per month unless stated. */
    fun loan(
        id: String, borrowerId: String, rupees: Long, lending: String = "2027-02-01", rate: String = "2",
        period: InterestRatePeriod = InterestRatePeriod.MONTHLY, repayments: List<Repayment> = emptyList(),
        type: LoanType = LoanType.OPEN_ENDED, maturity: String? = null, status: LoanStatus = LoanStatus.ACTIVE,
    ): LoanSnapshot {
        val cfg = Fx.config(rate, lending, period, CompoundingFrequency.NONE)
        val loan = Fx.loan(Fx.rs(rupees), lending, type, maturity, status, id).copy(borrowerId = borrowerId)
        return LoanSnapshot(loan, listOf(cfg), repayments.map { it.copy(loanId = id) }).also { snapshots += it }
    }

    private fun snapshot(loanId: String) = snapshots.first { it.loan.id == loanId }

    override suspend fun portfolio(): PortfolioView = PortfolioCalculator.compute(borrowers, snapshots, today)
    override suspend fun loanDetail(loanId: String): LoanDetailView? {
        val s = snapshots.firstOrNull { it.loan.id == loanId } ?: return null
        return PortfolioCalculator.loanDetail(s, borrowers.first { it.id == s.loan.borrowerId }, today)
    }
    override suspend fun repayments(loanId: String): List<Repayment> = snapshot(loanId).repayments.filter { !it.isReversed }
    override suspend fun balanceOn(loanId: String, date: LocalDate): DomainResult<LoanBalance> = LoanBalanceCalculator.calculate(snapshot(loanId), date)
    override suspend fun preview(input: NewRepayment): DomainResult<RepaymentPreview> {
        val s = snapshots.firstOrNull { it.loan.id == input.loanId } ?: return com.daraza.app.domain.error.DomainError.LoanNotFound(input.loanId).asFailure()
        val prepared = LoanOperations.prepareRepayment(s, input, input.id ?: "preview", Fx.T0, today)
        return when (prepared) {
            is DomainResult.Failure -> prepared.error.asFailure()
            is DomainResult.Success -> {
                val p = prepared.value
                RepaymentPreview(
                    input.repaymentDate, input.amount, com.daraza.app.domain.model.RepaymentAllocation.INTEREST_FIRST,
                    p.balanceBefore.outstandingPrincipal, p.balanceBefore.totalInterest,
                    p.repayment.allocationToInterest, p.repayment.allocationToPrincipal,
                    p.balanceAfter.outstandingPrincipal, p.balanceAfter.totalInterest, p.balanceAfter.totalOutstanding, p.settlesLoan,
                ).asSuccess()
            }
        }
    }
    override suspend fun simulateRepayment(
        input: NewRepayment,
        principalBasis: InterestPrincipalBasis,
        projectionDate: java.time.LocalDate?,
    ): DomainResult<RepaymentSimulation> {
        val s = snapshots.firstOrNull { it.loan.id == input.loanId } ?: return com.daraza.app.domain.error.DomainError.LoanNotFound(input.loanId).asFailure()
        return LoanOperations.simulateRepayment(s, input.amount, input.repaymentDate, today, Fx.T0, principalBasis, projectionDate)
    }
}

/** Deterministic ids for assertions. */
class CountingIds : IdGenerator {
    private var n = 0
    override fun newId() = "id-${++n}"
}
