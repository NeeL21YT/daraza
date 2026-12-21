package com.daraza.app.data.repository

import com.daraza.app.data.local.DarazaDatabase
import com.daraza.app.data.local.toDomain
import com.daraza.app.data.local.toEntity
import com.daraza.app.domain.IdGenerator
import com.daraza.app.domain.error.DomainError
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.error.asFailure
import com.daraza.app.domain.error.asSuccess
import com.daraza.app.domain.error.errorOrNull
import com.daraza.app.domain.error.getOrNull
import com.daraza.app.domain.error.getOrThrow
import com.daraza.app.domain.model.Borrower
import com.daraza.app.domain.model.FinancialTransaction
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.Loan
import com.daraza.app.domain.model.LoanBalance
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.NewBorrower
import com.daraza.app.domain.model.NewLoan
import com.daraza.app.domain.model.NewRepayment
import com.daraza.app.domain.model.PaymentMethod
import com.daraza.app.domain.model.Repayment
import com.daraza.app.domain.repository.BorrowerRepository
import com.daraza.app.domain.repository.InterestRepository
import com.daraza.app.domain.repository.LoanEdit
import com.daraza.app.domain.repository.LoanRepository
import com.daraza.app.domain.repository.NewLoanRequest
import com.daraza.app.domain.repository.RepaymentRepository
import com.daraza.app.domain.validation.BorrowerValidator
import com.daraza.app.domain.validation.InterestConfigurationValidator
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Builds the four Room-backed repositories over one shared transactional service. */
class RoomLendingRepositories(db: DarazaDatabase, clock: Clock, ids: IdGenerator = IdGenerator.Uuid) {
    private val service = LendingService(db, clock, ids)
    val borrowers: BorrowerRepository = RoomBorrowerRepository(db, service, clock, ids)
    val interest: InterestRepository = RoomInterestRepository(db, service, clock, ids)
    val loans: LoanRepository = RoomLoanRepository(db, service)
    val repayments: RepaymentRepository = RoomRepaymentRepository(db, service)
}

private class RoomBorrowerRepository(
    db: DarazaDatabase,
    private val service: LendingService,
    private val clock: Clock,
    private val ids: IdGenerator,
) : BorrowerRepository {
    private val dao = db.borrowerDao()
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MILLIS)

    override suspend fun createBorrower(input: NewBorrower): DomainResult<Borrower> = service.atomic {
        val v = BorrowerValidator.validate(input)
        val clean = v.getOrNull() ?: return@atomic v.errorOrNull()!!.asFailure()
        input.id?.let { existingId -> dao.get(existingId)?.let { return@atomic it.toDomain().asSuccess() } }
        val at = now()
        val borrower = Borrower(input.id ?: ids.newId(), clean.name, clean.phoneNumber, clean.email, clean.address, clean.notes, at, at, false)
        dao.insert(borrower.toEntity())
        borrower.asSuccess()
    }

    override suspend fun getBorrower(id: String): DomainResult<Borrower> = service.atomic {
        (dao.get(id) ?: return@atomic DomainError.BorrowerNotFound(id).asFailure()).toDomain().asSuccess()
    }

    override fun observeBorrowers(includeArchived: Boolean): Flow<List<Borrower>> =
        (if (includeArchived) dao.observeAll() else dao.observeActive()).map { list -> list.map { it.toDomain() } }

    override suspend fun listActiveNames(): List<String> = dao.listActiveNames()

    override suspend fun updateBorrower(id: String, input: NewBorrower): DomainResult<Borrower> = service.atomic {
        val v = BorrowerValidator.validate(input)
        val clean = v.getOrNull() ?: return@atomic v.errorOrNull()!!.asFailure()
        val existing = dao.get(id) ?: return@atomic DomainError.BorrowerNotFound(id).asFailure()
        val updated = existing.copy(
            name = clean.name, phoneNumber = clean.phoneNumber, email = clean.email, address = clean.address, notes = clean.notes,
            updatedAt = now().toEpochMilli(),
        )
        dao.update(updated)
        updated.toDomain().asSuccess()
    }

    private suspend fun setArchived(id: String, archived: Boolean): DomainResult<Borrower> = service.atomic {
        val existing = dao.get(id) ?: return@atomic DomainError.BorrowerNotFound(id).asFailure()
        val updated = existing.copy(isArchived = archived, updatedAt = now().toEpochMilli())
        dao.update(updated)
        updated.toDomain().asSuccess()
    }

    override suspend fun archiveBorrower(id: String) = setArchived(id, true)
    override suspend fun unarchiveBorrower(id: String) = setArchived(id, false)
}

private class RoomInterestRepository(
    db: DarazaDatabase,
    private val service: LendingService,
    private val clock: Clock,
    private val ids: IdGenerator,
) : InterestRepository {
    private val dao = db.interestConfigurationDao()

    override suspend fun createConfiguration(config: InterestConfiguration): DomainResult<InterestConfiguration> = service.atomic {
        val candidate = if (config.id.isBlank()) config.copy(id = ids.newId()) else config
        val v = InterestConfigurationValidator.validate(candidate)
        val valid = v.getOrNull() ?: return@atomic v.errorOrNull()!!.asFailure()
        if (dao.get(valid.id) != null) return@atomic DomainError.InvalidInterestConfiguration("configuration ${valid.id} already exists").asFailure()
        dao.insert(valid.toEntity())
        valid.asSuccess()
    }

    override suspend fun updateConfiguration(config: InterestConfiguration): DomainResult<InterestConfiguration> = service.atomic {
        val v = InterestConfigurationValidator.validate(config)
        val valid = v.getOrNull() ?: return@atomic v.errorOrNull()!!.asFailure()
        val existing = dao.get(valid.id) ?: return@atomic DomainError.InterestConfigurationNotFound(valid.id).asFailure()
        if (dao.usageCount(valid.id) > 0) return@atomic DomainError.InterestConfigurationInUse(valid.id).asFailure()
        val updated = valid.copy(createdAt = Instant.ofEpochMilli(existing.createdAt))
        dao.update(updated.toEntity())
        updated.asSuccess()
    }

    override suspend fun getConfiguration(id: String): DomainResult<InterestConfiguration> = service.atomic {
        (dao.get(id) ?: return@atomic DomainError.InterestConfigurationNotFound(id).asFailure()).toDomain().asSuccess()
    }
}

private class RoomLoanRepository(
    db: DarazaDatabase,
    private val service: LendingService,
) : LoanRepository {
    private val loanDao = db.loanDao()
    private val ledgerDao = db.financialTransactionDao()

    override suspend fun createLoan(input: NewLoan) = service.createLoan(input)
    override suspend fun createLoanWithConfiguration(request: NewLoanRequest) = service.createLoanWithConfiguration(request)
    override suspend fun getLoan(id: String) = service.getLoan(id)
    override fun observeLoans(): Flow<List<Loan>> = loanDao.observeAll().map { l -> l.map { it.toDomain() } }
    override fun observeLoansForBorrower(borrowerId: String): Flow<List<Loan>> =
        loanDao.observeForBorrower(borrowerId).map { l -> l.map { it.toDomain() } }

    override suspend fun updateLoan(edit: LoanEdit) = service.updateLoan(edit)
    override suspend fun activateLoan(loanId: String) = service.activateLoan(loanId)
    override suspend fun cancelLoan(loanId: String, reason: String) = service.cancelLoan(loanId, reason)
    override suspend fun getLoanBalance(loanId: String, asOfDate: LocalDate, asKnownAt: Instant?): DomainResult<LoanBalance> =
        service.getLoanBalance(loanId, asOfDate, asKnownAt)

    override suspend fun changeInterestConfiguration(loanId: String, newConfiguration: InterestConfiguration) =
        service.changeConfiguration(loanId, newConfiguration)

    override suspend fun getInterestConfigurations(loanId: String) = service.getConfigurations(loanId)

    override suspend fun recordInterestAdjustment(loanId: String, amount: Money, effectiveDate: LocalDate, reason: String) =
        service.adjustInterest(loanId, amount, effectiveDate, reason)

    override suspend fun reverseInterestAdjustment(transactionId: String, reason: String) = service.reverseAdjustment(transactionId, reason)

    override suspend fun settleLoan(loanId: String, date: LocalDate, paymentMethod: PaymentMethod, reference: String?, notes: String?) =
        service.settleLoan(loanId, date, paymentMethod, reference, notes)

    override suspend fun refreshLoanStatus(loanId: String, asOfDate: LocalDate) = service.refreshStatus(loanId, asOfDate)
    override suspend fun getTransactions(loanId: String): DomainResult<List<FinancialTransaction>> = service.getTransactions(loanId)

    override fun observeTransactions(loanId: String): Flow<List<FinancialTransaction>> =
        // The currency comes from the loan row at collection time; one cheap lookup per emission.
        ledgerDao.observeForLoan(loanId).map { rows ->
            val currency = loanDao.get(loanId)?.currencyCode ?: Money.DEFAULT_CURRENCY
            rows.map { it.toDomain(currency) }
        }
}

private class RoomRepaymentRepository(
    db: DarazaDatabase,
    private val service: LendingService,
) : RepaymentRepository {
    private val loanDao = db.loanDao()
    private val repaymentDao = db.repaymentDao()

    override suspend fun recordRepayment(input: NewRepayment) = service.recordRepayment(input)
    override suspend fun getRepayments(loanId: String, includeReversed: Boolean) = service.getRepayments(loanId, includeReversed)

    override fun observeRepayments(loanId: String): Flow<List<Repayment>> =
        repaymentDao.observeForLoan(loanId).map { rows ->
            val currency = loanDao.get(loanId)?.currencyCode ?: Money.DEFAULT_CURRENCY
            rows.map { it.toDomain(currency) }
        }

    override suspend fun previewRepayment(input: NewRepayment, replacingRepaymentId: String?) = service.previewRepayment(input, replacingRepaymentId)
    override suspend fun simulateRepayment(
        input: NewRepayment,
        principalBasis: com.daraza.app.domain.model.InterestPrincipalBasis,
        projectionDate: LocalDate?,
    ) = service.simulateRepayment(input, principalBasis, projectionDate)
    override suspend fun reverseRepayment(repaymentId: String, reason: String) = service.reverseRepayment(repaymentId, reason)
    override suspend fun replaceRepayment(repaymentId: String, replacement: NewRepayment, reason: String) =
        service.replaceRepayment(repaymentId, replacement, reason)
}
