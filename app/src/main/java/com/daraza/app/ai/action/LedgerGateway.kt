package com.daraza.app.ai.action

import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.model.InterestPrincipalBasis
import com.daraza.app.domain.model.LoanBalance
import com.daraza.app.domain.model.LoanDetailView
import com.daraza.app.domain.model.NewRepayment
import com.daraza.app.domain.model.PortfolioView
import com.daraza.app.domain.model.Repayment
import com.daraza.app.domain.model.RepaymentPreview
import com.daraza.app.domain.model.RepaymentSimulation
import com.daraza.app.domain.repository.BorrowerRepository
import com.daraza.app.domain.repository.LoanRepository
import com.daraza.app.domain.repository.PortfolioRepository
import com.daraza.app.domain.repository.RepaymentRepository
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf

/**
 * The assistant's READ-ONLY window onto the ledger. Every number comes from the Stage 2 engine through the existing repositories
 * (`PortfolioRepository`, `LoanRepository.getLoanBalance`, `RepaymentRepository.previewRepayment`). Nothing here writes.
 */
interface LedgerGateway {
    val today: LocalDate
    suspend fun portfolio(): PortfolioView
    suspend fun activeBorrowerNames(): List<String> =
        portfolio().borrowers.filter { !it.borrower.isArchived }.map { it.borrower.name }
    suspend fun loanDetail(loanId: String): LoanDetailView?
    suspend fun repayments(loanId: String): List<Repayment>
    suspend fun balanceOn(loanId: String, date: LocalDate): DomainResult<LoanBalance>
    suspend fun preview(input: NewRepayment): DomainResult<RepaymentPreview>
    suspend fun simulateRepayment(
        input: NewRepayment,
        principalBasis: InterestPrincipalBasis = InterestPrincipalBasis.REMAINING_PRINCIPAL,
        projectionDate: LocalDate? = null,
    ): DomainResult<RepaymentSimulation>
}

class RepositoryLedgerGateway(
    private val portfolioRepository: PortfolioRepository,
    private val loanRepository: LoanRepository,
    private val repaymentRepository: RepaymentRepository,
    private val todayProvider: () -> LocalDate,
    private val borrowerRepository: BorrowerRepository? = null,
) : LedgerGateway {
    override val today: LocalDate get() = todayProvider()
    override suspend fun portfolio(): PortfolioView = portfolioRepository.observePortfolio(flowOf(today)).first()
    override suspend fun activeBorrowerNames(): List<String> =
        borrowerRepository?.listActiveNames() ?: super.activeBorrowerNames()
    override suspend fun loanDetail(loanId: String): LoanDetailView? = portfolioRepository.observeLoanDetail(loanId, flowOf(today)).first()
    override suspend fun repayments(loanId: String): List<Repayment> =
        (repaymentRepository.getRepayments(loanId, includeReversed = false) as? DomainResult.Success)?.value.orEmpty()
    override suspend fun balanceOn(loanId: String, date: LocalDate) = loanRepository.getLoanBalance(loanId, date)
    override suspend fun preview(input: NewRepayment) = repaymentRepository.previewRepayment(input)
    override suspend fun simulateRepayment(
        input: NewRepayment,
        principalBasis: InterestPrincipalBasis,
        projectionDate: LocalDate?,
    ) = repaymentRepository.simulateRepayment(input, principalBasis, projectionDate)
}
