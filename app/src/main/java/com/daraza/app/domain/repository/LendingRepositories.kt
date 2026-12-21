package com.daraza.app.domain.repository

import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.model.Borrower
import com.daraza.app.domain.model.FinancialTransaction
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.InterestPrincipalBasis
import com.daraza.app.domain.model.Loan
import com.daraza.app.domain.model.LoanBalance
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.NewBorrower
import com.daraza.app.domain.model.NewLoan
import com.daraza.app.domain.model.NewRepayment
import com.daraza.app.domain.model.PaymentMethod
import com.daraza.app.domain.model.Repayment
import com.daraza.app.domain.model.RepaymentPreview
import com.daraza.app.domain.model.RepaymentSimulation
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow

/*
 * Repository contracts for the lending domain. Implementations persist and enforce transactions;
 * they contain NO calculation logic (that lives in domain.finance). Every suspend operation returns a
 * DomainResult: the UI never sees raw database exceptions. Every multi-record change is atomic.
 */

interface BorrowerRepository {
    suspend fun createBorrower(input: NewBorrower): DomainResult<Borrower>
    suspend fun getBorrower(id: String): DomainResult<Borrower>

    /** Active borrowers by default; pass true to include archived ones. */
    fun observeBorrowers(includeArchived: Boolean = false): Flow<List<Borrower>>
    suspend fun listActiveNames(): List<String>
    suspend fun updateBorrower(id: String, input: NewBorrower): DomainResult<Borrower>

    /** Hides the borrower while preserving every loan, repayment and ledger entry. Borrowers are never deleted. */
    suspend fun archiveBorrower(id: String): DomainResult<Borrower>
    suspend fun unarchiveBorrower(id: String): DomainResult<Borrower>
}

interface InterestRepository {
    /** Assigns an id when [config] has a blank one. */
    suspend fun createConfiguration(config: InterestConfiguration): DomainResult<InterestConfiguration>

    /** Only allowed while no loan uses the configuration; otherwise record a rate change on the loan. */
    suspend fun updateConfiguration(config: InterestConfiguration): DomainResult<InterestConfiguration>
    suspend fun getConfiguration(id: String): DomainResult<InterestConfiguration>
}

/** Editable terms of a loan. The lending date is fixed for the life of a loan. */
data class LoanEdit(
    val loanId: String,
    val expectedVersion: Long,
    val principal: Money,
    val loanType: LoanType,
    val maturityDate: LocalDate?,
    val notes: String?,
)

/**
 * Everything needed to create a loan in ONE transaction: the loan, its interest configuration and the ledger entry.
 * [requestId] becomes the loan id, so repeating the same request (double tap, retry) returns the existing loan
 * instead of creating a duplicate. [configuration]'s `effectiveDate` must be the lending date; its id is assigned by the repository.
 */
data class NewLoanRequest(
    val requestId: String,
    val borrowerId: String,
    val principal: Money,
    val lendingDate: LocalDate,
    val loanType: LoanType,
    val maturityDate: LocalDate?,
    val configuration: InterestConfiguration,
    val notes: String? = null,
)

interface LoanRepository {
    suspend fun createLoan(input: NewLoan): DomainResult<Loan>

    /** Atomic and idempotent creation (configuration + loan + ledger entry in one transaction). Used by the loan wizard. */
    suspend fun createLoanWithConfiguration(request: NewLoanRequest): DomainResult<Loan>
    suspend fun getLoan(id: String): DomainResult<Loan>
    fun observeLoans(): Flow<List<Loan>>
    fun observeLoansForBorrower(borrowerId: String): Flow<List<Loan>>

    /** Optimistic concurrency via [LoanEdit.expectedVersion]. Principal/type/maturity are locked once any repayment or adjustment exists. */
    suspend fun updateLoan(edit: LoanEdit): DomainResult<Loan>
    suspend fun activateLoan(loanId: String): DomainResult<Loan>

    /** Cancels a loan that has no repayments or adjustments. Recorded as a reversal of the creation entry. */
    suspend fun cancelLoan(loanId: String, reason: String): DomainResult<Loan>

    /** THE balance API: value a loan on any date. [asKnownAt] reconstructs what was known at that instant. */
    suspend fun getLoanBalance(loanId: String, asOfDate: LocalDate, asKnownAt: Instant? = null): DomainResult<LoanBalance>

    /** Adds a configuration taking effect from its own effective date; never alters interest before that date. */
    suspend fun changeInterestConfiguration(loanId: String, newConfiguration: InterestConfiguration): DomainResult<Loan>
    suspend fun getInterestConfigurations(loanId: String): DomainResult<List<InterestConfiguration>>

    /** Positive adds interest owed, negative waives it. A reason is mandatory. */
    suspend fun recordInterestAdjustment(loanId: String, amount: Money, effectiveDate: LocalDate, reason: String): DomainResult<FinancialTransaction>
    suspend fun reverseInterestAdjustment(transactionId: String, reason: String): DomainResult<FinancialTransaction>

    /** Pays the exact total outstanding on [date] and closes the loan. Never happens automatically. */
    suspend fun settleLoan(
        loanId: String,
        date: LocalDate,
        paymentMethod: PaymentMethod = PaymentMethod.CASH,
        reference: String? = null,
        notes: String? = null,
    ): DomainResult<Repayment>

    /** Persists the lifecycle status (matured/overdue/settled) as of [asOfDate] and writes the missing ledger events once. */
    suspend fun refreshLoanStatus(loanId: String, asOfDate: LocalDate): DomainResult<Loan>

    suspend fun getTransactions(loanId: String): DomainResult<List<FinancialTransaction>>
    fun observeTransactions(loanId: String): Flow<List<FinancialTransaction>>
}

interface RepaymentRepository {
    /** Validates, allocates (using the loan's policy), stores the permanent split, and appends ledger entries, atomically. */
    suspend fun recordRepayment(input: NewRepayment): DomainResult<Repayment>

    /** Oldest first (date, then recording order). */
    suspend fun getRepayments(loanId: String, includeReversed: Boolean = true): DomainResult<List<Repayment>>
    fun observeRepayments(loanId: String): Flow<List<Repayment>>

    /**
     * Shows what [input] would do (allocation, remaining balances, whether it settles the loan) WITHOUT saving anything.
     * With [replacingRepaymentId], previews as if that repayment had already been reversed (the audited-correction flow).
     */
    suspend fun previewRepayment(input: NewRepayment, replacingRepaymentId: String? = null): DomainResult<RepaymentPreview>

    /** Read-only what-if simulation of a hypothetical repayment on today or a future date, including 1-month impact. */
    suspend fun simulateRepayment(
        input: NewRepayment,
        principalBasis: InterestPrincipalBasis = InterestPrincipalBasis.REMAINING_PRINCIPAL,
        projectionDate: LocalDate? = null,
    ): DomainResult<RepaymentSimulation>

    /** Only the most recent active entry of a loan can be reversed. A reason is mandatory. */
    suspend fun reverseRepayment(repaymentId: String, reason: String): DomainResult<Repayment>

    /** Audited edit: reversal of [repaymentId] plus a replacement, in one transaction. */
    suspend fun replaceRepayment(repaymentId: String, replacement: NewRepayment, reason: String): DomainResult<Repayment>
}
