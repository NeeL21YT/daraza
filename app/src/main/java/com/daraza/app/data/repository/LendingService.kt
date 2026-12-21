package com.daraza.app.data.repository

import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteException
import androidx.room.withTransaction
import com.daraza.app.data.local.DarazaDatabase
import com.daraza.app.data.local.FinancialTransactionEntity
import com.daraza.app.data.local.LoanEntity
import com.daraza.app.data.local.LoanInterestConfigurationEntity
import com.daraza.app.data.local.MetadataCodec
import com.daraza.app.data.local.toDomain
import com.daraza.app.data.local.toEntity
import com.daraza.app.domain.IdGenerator
import com.daraza.app.domain.error.DomainError
import com.daraza.app.domain.error.DomainException
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.error.asFailure
import com.daraza.app.domain.error.asSuccess
import com.daraza.app.domain.error.errorOrNull
import com.daraza.app.domain.error.getOrThrow
import com.daraza.app.domain.finance.LoanBalanceCalculator
import com.daraza.app.domain.finance.LoanOperations
import com.daraza.app.domain.finance.LoanSnapshot
import com.daraza.app.domain.model.FinancialTransaction
import com.daraza.app.domain.model.InterestAdjustment
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.Loan
import com.daraza.app.domain.model.LoanBalance
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.NewLoan
import com.daraza.app.domain.model.NewRepayment
import com.daraza.app.domain.model.PaymentMethod
import com.daraza.app.domain.model.Repayment
import com.daraza.app.domain.model.RepaymentPreview
import com.daraza.app.domain.model.TransactionType
import com.daraza.app.domain.repository.LoanEdit
import com.daraza.app.domain.repository.NewLoanRequest
import com.daraza.app.domain.validation.InterestConfigurationValidator
import com.daraza.app.domain.validation.LoanValidator
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Transactional orchestration for the lending tables. It persists what the pure domain layer
 * (`LoanOperations`, `LoanBalanceCalculator`) decides and appends the audit ledger; it never calculates money itself.
 *
 * Every public operation runs in ONE Room transaction: if any step fails, nothing is written.
 */
internal class LendingService(
    private val db: DarazaDatabase,
    private val clock: Clock,
    private val ids: IdGenerator,
) {
    private val borrowers = db.borrowerDao()
    private val configs = db.interestConfigurationDao()
    private val loans = db.loanDao()
    private val links = db.loanInterestConfigurationDao()
    private val repayments = db.repaymentDao()
    private val ledger = db.financialTransactionDao()

    private class Rollback(val error: DomainError) : RuntimeException(error.message, null, false, false)

    // ------------------------------------------------------------------ transaction + error mapping

    suspend fun <T> atomic(block: suspend () -> DomainResult<T>): DomainResult<T> = try {
        db.withTransaction {
            when (val result = block()) {
                is DomainResult.Success -> result
                is DomainResult.Failure -> throw Rollback(result.error) // roll back everything written so far
            }
        }
    } catch (e: Rollback) {
        e.error.asFailure()
    } catch (e: DomainException) {
        e.error.asFailure()
    } catch (_: ArithmeticException) {
        DomainError.FinancialOverflow.asFailure()
    } catch (e: SQLiteConstraintException) {
        mapConstraint(e).asFailure()
    } catch (_: SQLiteException) {
        DomainError.StorageFailure("the local database reported an error").asFailure()
    } catch (_: IllegalArgumentException) {
        DomainError.StorageFailure("a stored value could not be read").asFailure()
    }

    private fun mapConstraint(e: SQLiteConstraintException): DomainError {
        val m = e.message.orEmpty()
        return when {
            "UNIQUE" in m && "financial_transactions" in m -> DomainError.DuplicateTransaction("")
            "FOREIGN KEY" in m -> DomainError.StorageFailure("a related record is missing or still in use")
            else -> DomainError.StorageFailure("a database rule rejected this change")
        }
    }

    fun today(): LocalDate = LocalDate.now(clock)

    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MILLIS)

    /** A recording time strictly after everything already recorded on this loan, so entry order is total and stable. */
    private suspend fun nextRecordedAt(loanId: String): Instant {
        val last = ledger.maxRecordedAt(loanId)
        val now = now()
        return if (last != null && !now.isAfter(Instant.ofEpochMilli(last))) Instant.ofEpochMilli(last + 1) else now
    }

    // ------------------------------------------------------------------ loading

    suspend fun load(loanId: String): DomainResult<LoanSnapshot> {
        val loanEntity = loans.get(loanId) ?: return DomainError.LoanNotFound(loanId).asFailure()
        return SnapshotAssembler.assemble(
            loanEntity, links.configurationsForLoan(loanId), repayments.forLoan(loanId), ledger.forLoan(loanId),
        ).asSuccess()
    }

    private suspend fun loadOrThrow(loanId: String): LoanSnapshot = load(loanId).getOrThrow()

    private fun balanceOrThrow(s: LoanSnapshot, date: LocalDate): LoanBalance = LoanBalanceCalculator.calculate(s, date).getOrThrow()

    // ------------------------------------------------------------------ ledger

    private suspend fun append(
        loan: Loan,
        type: TransactionType,
        amountPaise: Long,
        effectiveDate: LocalDate,
        recordedAt: Instant,
        description: String,
        key: String?,
        related: String? = null,
        metadata: Map<String, String> = emptyMap(),
        id: String = ids.newId(),
    ): String {
        if (ledger.get(id) != null || (key != null && ledger.findByKey(key) != null)) {
            throw DomainException(DomainError.DuplicateTransaction(id))
        }
        ledger.insert(
            FinancialTransactionEntity(
                id = id, loanId = loan.id, transactionType = type.name, amountPaise = amountPaise,
                effectiveDate = effectiveDate.toString(), recordedAt = recordedAt.toEpochMilli(), description = description,
                relatedTransactionId = related, metadata = MetadataCodec.encode(metadata), idempotencyKey = key,
            ),
        )
        return id
    }

    /** Writes REVERSAL entries cancelling the entry stored under [mainKey] and every dependent entry (accrual, capitalisation, settlement). */
    private suspend fun reverseLedger(loan: Loan, entryId: String, mainKey: String, reason: String, recordedAt: Instant) {
        val keys = listOf(mainKey, "accrued:$entryId", "capitalized:$entryId", "settled:$entryId")
        for (key in keys) {
            val original = ledger.findByKey(key) ?: continue
            append(
                loan, TransactionType.REVERSAL, kotlin.math.abs(original.amountPaise), LocalDate.parse(original.effectiveDate), recordedAt,
                "Reversal of ${original.transactionType}: ${reason.trim()}", key = "reversal:${original.id}", related = original.id,
                metadata = mapOf(LedgerMeta.REASON to reason.trim(), LedgerMeta.REVERSED_TYPE to original.transactionType),
            )
        }
    }

    /** INTEREST_ACCRUED / INTEREST_CAPITALIZED entries describing interest generated since the previous active entry. */
    private suspend fun postInterest(loan: Loan, entryId: String, date: LocalDate, generated: Long, capitalized: Long, recordedAt: Instant) {
        if (generated > 0) {
            append(loan, TransactionType.INTEREST_ACCRUED, generated, date, recordedAt, "Interest accrued up to $date", "accrued:$entryId",
                metadata = mapOf(LedgerMeta.THROUGH to date.toString(), LedgerMeta.ENTRY to entryId))
        }
        if (capitalized > 0) {
            append(loan, TransactionType.INTEREST_CAPITALIZED, capitalized, date, recordedAt, "Interest capitalised up to $date", "capitalized:$entryId",
                metadata = mapOf(LedgerMeta.THROUGH to date.toString(), LedgerMeta.ENTRY to entryId))
        }
    }

    // ------------------------------------------------------------------ lifecycle

    /** After a change: post missing matured/overdue events once, then persist the up-to-date status and bump the version. */
    private suspend fun finish(loanId: String, recordedAt: Instant): Loan {
        val snap = loadOrThrow(loanId)
        val loan = snap.loan
        val asOf = maxOf(today(), loan.lendingDate)
        val balance = balanceOrThrow(snap, asOf)
        postLifecycleEvents(snap, asOf, recordedAt)
        val updated = loans.get(loanId)!!.copy(status = balance.status.name, updatedAt = recordedAt.toEpochMilli(), version = loan.version + 1)
        loans.update(updated)
        return updated.toDomain()
    }

    private suspend fun postLifecycleEvents(snap: LoanSnapshot, asOf: LocalDate, recordedAt: Instant) {
        val loan = snap.loan
        val maturity = loan.maturityDate
        if (loan.loanType != LoanType.FIXED_TERM || maturity == null) return
        if (loan.status == LoanStatus.DRAFT || loan.status == LoanStatus.CANCELLED) return
        if (!asOf.isBefore(maturity) && ledger.findByKey("matured:${loan.id}") == null) {
            val b = balanceOrThrow(snap, maturity)
            if (b.totalOutstanding.isPositive) {
                append(loan, TransactionType.LOAN_MATURED, b.totalOutstanding.amountInPaise, maturity, recordedAt,
                    "Loan reached its maturity date with an unpaid balance", "matured:${loan.id}")
            }
        }
        val dayAfter = maturity.plusDays(1)
        if (!asOf.isBefore(dayAfter) && ledger.findByKey("overdue:${loan.id}") == null) {
            val b = balanceOrThrow(snap, dayAfter)
            if (b.totalOutstanding.isPositive) {
                append(loan, TransactionType.LOAN_OVERDUE, b.totalOutstanding.amountInPaise, dayAfter, recordedAt,
                    "Loan is overdue", "overdue:${loan.id}")
            }
        }
    }

    // ------------------------------------------------------------------ loans

    /** Validates and inserts a loan, its configuration link and the LOAN_CREATED entry. Must run inside [atomic]. */
    private suspend fun createLoanInside(loanId: String, input: NewLoan, cfg: InterestConfiguration): DomainResult<Loan> {
        val borrower = borrowers.get(input.borrowerId) ?: return DomainError.BorrowerNotFound(input.borrowerId).asFailure()
        if (borrower.isArchived) return DomainError.BorrowerArchived(input.borrowerId).asFailure()
        InterestConfigurationValidator.validate(cfg).errorOrNull()?.let { return it.asFailure() }
        LoanValidator.validateNewLoan(input, cfg).errorOrNull()?.let { return it.asFailure() }

        val at = now()
        val loan = Loan(
            id = loanId, borrowerId = input.borrowerId, principal = input.principal, lendingDate = input.lendingDate,
            loanType = input.loanType, maturityDate = input.maturityDate, interestConfigurationId = cfg.id, status = input.status,
            notes = input.notes?.trim()?.takeIf { it.isNotEmpty() }, createdAt = at, updatedAt = at, version = 0,
        )
        loans.insert(loan.toEntity())
        links.insert(LoanInterestConfigurationEntity(loan.id, cfg.id))
        append(
            loan, TransactionType.LOAN_CREATED, loan.principal.amountInPaise, loan.lendingDate, at, "Loan created", "loan-created:${loan.id}",
            metadata = buildMap {
                put("borrowerId", loan.borrowerId); put("loanType", loan.loanType.name); put("configurationId", cfg.id)
                put("status", loan.status.name); loan.maturityDate?.let { put("maturityDate", it.toString()) }
            },
        )
        return loan.asSuccess()
    }

    suspend fun createLoan(input: NewLoan): DomainResult<Loan> = atomic {
        val cfg = configs.get(input.interestConfigurationId)?.toDomain()
            ?: return@atomic DomainError.InterestConfigurationNotFound(input.interestConfigurationId).asFailure()
        createLoanInside(ids.newId(), input, cfg)
    }

    /** Configuration + loan + ledger in one transaction. Repeating the same [NewLoanRequest.requestId] returns the stored loan. */
    suspend fun createLoanWithConfiguration(request: NewLoanRequest): DomainResult<Loan> = atomic {
        loans.get(request.requestId)?.let { existing ->
            return@atomic if (existing.borrowerId == request.borrowerId && existing.principalPaise == request.principal.amountInPaise) {
                existing.toDomain().asSuccess() // a repeated submission of the same request
            } else {
                DomainError.DuplicateTransaction(request.requestId).asFailure()
            }
        }
        val cfg = request.configuration.copy(id = ids.newId())
        val input = NewLoan(
            borrowerId = request.borrowerId, principal = request.principal, lendingDate = request.lendingDate, loanType = request.loanType,
            maturityDate = request.maturityDate, interestConfigurationId = cfg.id, notes = request.notes, status = LoanStatus.ACTIVE,
        )
        // Validate before writing anything; the configuration row is part of the same transaction as the loan.
        InterestConfigurationValidator.validate(cfg).errorOrNull()?.let { return@atomic it.asFailure() }
        configs.insert(cfg.toEntity())
        createLoanInside(request.requestId, input, cfg)
    }

    suspend fun getLoan(id: String): DomainResult<Loan> = atomic {
        (loans.get(id) ?: return@atomic DomainError.LoanNotFound(id).asFailure()).toDomain().asSuccess()
    }

    suspend fun updateLoan(edit: LoanEdit): DomainResult<Loan> = atomic {
        val snap = load(edit.loanId).let { if (it is DomainResult.Failure) return@atomic it else (it as DomainResult.Success).value }
        val loan = snap.loan
        if (loan.version != edit.expectedVersion) return@atomic DomainError.ConcurrentModification(loan.id).asFailure()
        if (loan.status == LoanStatus.SETTLED || loan.status == LoanStatus.CANCELLED) {
            return@atomic DomainError.LoanNotActive(loan.id, loan.status.name).asFailure()
        }
        val termsChanged = edit.principal != loan.principal || edit.loanType != loan.loanType || edit.maturityDate != loan.maturityDate
        if (termsChanged) {
            if (snap.repayments.isNotEmpty() || snap.adjustments.isNotEmpty()) return@atomic DomainError.LoanHasFinancialHistory(loan.id).asFailure()
            val candidate = NewLoan(loan.borrowerId, edit.principal, loan.lendingDate, edit.loanType, edit.maturityDate, loan.interestConfigurationId, edit.notes, loan.status)
            LoanValidator.validateNewLoan(candidate, snap.configurations.minBy { it.effectiveDate }).errorOrNull()?.let { return@atomic it.asFailure() }
        }
        val at = nextRecordedAt(loan.id)
        if (termsChanged) {
            append(
                loan, TransactionType.ADJUSTMENT, edit.principal.amountInPaise - loan.principal.amountInPaise, loan.lendingDate, at,
                "Loan terms edited before any repayment", "terms-edit:${loan.id}:${loan.version}",
                metadata = mapOf(
                    LedgerMeta.KIND to LedgerMeta.KIND_TERMS_EDIT,
                    "oldPrincipal" to loan.principal.amountInPaise.toString(), "newPrincipal" to edit.principal.amountInPaise.toString(),
                    "oldType" to loan.loanType.name, "newType" to edit.loanType.name,
                    "oldMaturity" to (loan.maturityDate?.toString() ?: ""), "newMaturity" to (edit.maturityDate?.toString() ?: ""),
                ),
            )
        }
        val entity = loans.get(loan.id)!!.copy(
            principalPaise = edit.principal.amountInPaise, loanType = edit.loanType.name, maturityDate = edit.maturityDate?.toString(),
            notes = edit.notes?.trim()?.takeIf { it.isNotEmpty() }, updatedAt = at.toEpochMilli(), version = loan.version + 1,
        )
        loans.update(entity)
        entity.toDomain().asSuccess()
    }

    suspend fun activateLoan(loanId: String): DomainResult<Loan> = atomic {
        val snap = load(loanId).let { if (it is DomainResult.Failure) return@atomic it else (it as DomainResult.Success).value }
        if (snap.loan.status != LoanStatus.DRAFT) return@atomic DomainError.LoanNotActive(loanId, snap.loan.status.name).asFailure()
        val at = nextRecordedAt(loanId)
        val entity = loans.get(loanId)!!.copy(status = LoanStatus.ACTIVE.name, updatedAt = at.toEpochMilli(), version = snap.loan.version + 1)
        loans.update(entity)
        finish(loanId, at).asSuccess()
    }

    suspend fun cancelLoan(loanId: String, reason: String): DomainResult<Loan> = atomic {
        val snap = load(loanId).let { if (it is DomainResult.Failure) return@atomic it else (it as DomainResult.Success).value }
        val loan = snap.loan
        if (reason.isBlank()) return@atomic DomainError.ReversalNotAllowed("a reason is required").asFailure()
        if (loan.status == LoanStatus.SETTLED || loan.status == LoanStatus.CANCELLED) return@atomic DomainError.LoanNotActive(loanId, loan.status.name).asFailure()
        if (snap.repayments.isNotEmpty() || snap.adjustments.isNotEmpty()) return@atomic DomainError.LoanHasFinancialHistory(loanId).asFailure()
        val at = nextRecordedAt(loanId)
        val entity = loans.get(loanId)!!.copy(status = LoanStatus.CANCELLED.name, updatedAt = at.toEpochMilli(), version = loan.version + 1)
        loans.update(entity)
        val created = ledger.findByKey("loan-created:$loanId")
        if (created != null) {
            append(loan, TransactionType.REVERSAL, created.amountPaise, LocalDate.parse(created.effectiveDate), at,
                "Loan cancelled: ${reason.trim()}", "reversal:${created.id}", related = created.id,
                metadata = mapOf(LedgerMeta.REASON to reason.trim(), LedgerMeta.REVERSED_TYPE to created.transactionType))
        }
        entity.toDomain().asSuccess()
    }

    suspend fun getLoanBalance(loanId: String, asOf: LocalDate, knownAt: Instant?): DomainResult<LoanBalance> = atomic {
        val snap = load(loanId).let { if (it is DomainResult.Failure) return@atomic it else (it as DomainResult.Success).value }
        LoanBalanceCalculator.calculate(snap, asOf, knownAt)
    }

    suspend fun getConfigurations(loanId: String): DomainResult<List<InterestConfiguration>> = atomic {
        if (loans.get(loanId) == null) return@atomic DomainError.LoanNotFound(loanId).asFailure()
        links.configurationsForLoan(loanId).map { it.toDomain() }.asSuccess()
    }

    suspend fun changeConfiguration(loanId: String, requested: InterestConfiguration): DomainResult<Loan> = atomic {
        val snap = load(loanId).let { if (it is DomainResult.Failure) return@atomic it else (it as DomainResult.Success).value }
        val loan = snap.loan
        if (loan.status == LoanStatus.SETTLED || loan.status == LoanStatus.DRAFT || loan.status == LoanStatus.CANCELLED) {
            return@atomic DomainError.LoanNotActive(loanId, loan.status.name).asFailure()
        }
        val cfg = if (requested.id.isBlank()) requested.copy(id = ids.newId()) else requested
        if (configs.get(cfg.id) != null) return@atomic DomainError.InvalidInterestConfiguration("configuration ${cfg.id} already exists").asFailure()
        val current = snap.configurations.maxBy { it.effectiveDate }
        InterestConfigurationValidator.validateRateChange(current, cfg).errorOrNull()?.let { return@atomic it.asFailure() }
        val latest = snap.events().lastOrNull()
        if (latest != null && cfg.effectiveDate.isBefore(latest.date)) {
            return@atomic DomainError.OutOfOrderEntry(cfg.effectiveDate, latest.date).asFailure()
        }
        val at = nextRecordedAt(loanId)
        configs.insert(cfg.toEntity())
        links.insert(LoanInterestConfigurationEntity(loanId, cfg.id))
        loans.update(loans.get(loanId)!!.copy(interestConfigurationId = cfg.id))
        append(
            loan, TransactionType.INTEREST_RATE_CHANGED, 0, cfg.effectiveDate, at,
            "Interest rate changed from ${current.rate.toPlainString()}% to ${cfg.rate.toPlainString()}% from ${cfg.effectiveDate}", "rate-change:${cfg.id}",
            metadata = mapOf(
                "oldConfigurationId" to current.id, "newConfigurationId" to cfg.id,
                "oldRate" to current.rate.toPlainString(), "newRate" to cfg.rate.toPlainString(),
                "oldRatePeriod" to current.ratePeriod.name, "newRatePeriod" to cfg.ratePeriod.name,
                "effectiveDate" to cfg.effectiveDate.toString(),
            ),
        )
        finish(loanId, at).asSuccess()
    }

    // ------------------------------------------------------------------ repayments

    /** Shared by record, replace and settle. Must run inside [atomic]. */
    private suspend fun recordInside(snapshot: LoanSnapshot, request: NewRepayment): DomainResult<Repayment> {
        val loan = snapshot.loan
        request.id?.let { clientId ->
            repayments.get(clientId)?.let { existing ->
                // The same request was already stored (double tap / retry): return it, never record a second repayment.
                return if (existing.loanId == loan.id) existing.toDomain(loan.currencyCode).asSuccess() else DomainError.DuplicateTransaction(clientId).asFailure()
            }
        }
        val at = nextRecordedAt(loan.id)
        val prepared = when (val r = LoanOperations.prepareRepayment(snapshot, request, request.id ?: ids.newId(), at, today())) {
            is DomainResult.Failure -> return r
            is DomainResult.Success -> r.value
        }
        val rep = prepared.repayment
        val ev = prepared.eventResult
        repayments.insert(rep.toEntity())
        postInterest(loan, rep.id, rep.repaymentDate, ev.interestGenerated, ev.capitalizedGenerated, at)
        append(
            loan, TransactionType.REPAYMENT_RECEIVED, rep.amount.amountInPaise, rep.repaymentDate, at, "Repayment received", "repayment:${rep.id}",
            metadata = buildMap {
                put("repaymentId", rep.id); put("interestPaise", rep.allocationToInterest.amountInPaise.toString())
                put("principalPaise", rep.allocationToPrincipal.amountInPaise.toString()); put("method", rep.paymentMethod.name)
                rep.reference?.let { put("reference", it) }
            },
        )
        if (prepared.settlesLoan) {
            append(loan, TransactionType.LOAN_SETTLED, 0, rep.repaymentDate, at, "Loan settled in full", "settled:${rep.id}",
                metadata = mapOf("repaymentId" to rep.id))
        }
        finish(loan.id, at)
        return rep.asSuccess()
    }

    suspend fun recordRepayment(input: NewRepayment): DomainResult<Repayment> = atomic {
        val snap = load(input.loanId).let { if (it is DomainResult.Failure) return@atomic it else (it as DomainResult.Success).value }
        recordInside(snap, input)
    }

    suspend fun settleLoan(loanId: String, date: LocalDate, method: PaymentMethod, reference: String?, notes: String?): DomainResult<Repayment> = atomic {
        val snap = load(loanId).let { if (it is DomainResult.Failure) return@atomic it else (it as DomainResult.Success).value }
        if (snap.loan.status == LoanStatus.SETTLED) return@atomic DomainError.LoanAlreadySettled(loanId).asFailure()
        val balance = when (val b = LoanBalanceCalculator.calculate(snap, date)) {
            is DomainResult.Failure -> return@atomic b
            is DomainResult.Success -> b.value
        }
        if (balance.totalOutstanding.isZero) return@atomic DomainError.LoanAlreadySettled(loanId).asFailure()
        recordInside(snap, NewRepayment(loanId, balance.totalOutstanding, date, method, reference, notes))
    }

    /** Read-only: what would this repayment do? Nothing is written. */
    suspend fun previewRepayment(request: NewRepayment, replacing: String?): DomainResult<RepaymentPreview> = atomic {
        var snapshot = load(request.loanId).let { if (it is DomainResult.Failure) return@atomic it else (it as DomainResult.Success).value }
        val at = nextRecordedAt(request.loanId)
        if (replacing != null) {
            val old = snapshot.repayments.firstOrNull { it.id == replacing } ?: return@atomic DomainError.RepaymentNotFound(replacing).asFailure()
            if (old.isReversed) return@atomic DomainError.RepaymentAlreadyReversed(replacing).asFailure()
            LoanOperations.checkReversible(snapshot, replacing)?.let { return@atomic it.asFailure() }
            // Treat the repayment being replaced as already reversed; a loan it had settled is open again.
            snapshot = snapshot.copy(
                loan = if (snapshot.loan.status == LoanStatus.SETTLED) snapshot.loan.copy(status = LoanStatus.ACTIVE) else snapshot.loan,
                repayments = snapshot.repayments.map { if (it.id == replacing) it.copy(reversedAt = at) else it },
            )
        }
        val policyDate = request.repaymentDate
        val prepared = when (val r = LoanOperations.prepareRepayment(snapshot, request, "preview", at.plusMillis(1), today())) {
            is DomainResult.Failure -> return@atomic r
            is DomainResult.Success -> r.value
        }
        val after = prepared.balanceAfter
        RepaymentPreview(
            repaymentDate = policyDate,
            amount = request.amount,
            allocationPolicy = snapshot.configurations().last { !it.effectiveDate.isAfter(policyDate) }.repaymentAllocation,
            outstandingPrincipalBefore = prepared.balanceBefore.outstandingPrincipal,
            outstandingInterestBefore = prepared.balanceBefore.totalInterest,
            toInterest = prepared.repayment.allocationToInterest,
            toPrincipal = prepared.repayment.allocationToPrincipal,
            remainingPrincipal = after.outstandingPrincipal,
            remainingInterest = after.totalInterest,
            remainingTotal = after.totalOutstanding,
            settlesLoan = prepared.settlesLoan,
        ).asSuccess()
    }

    /** Read-only what-if simulation supporting today or future repayment dates; never writes anything. */
    suspend fun simulateRepayment(
        request: NewRepayment,
        principalBasis: com.daraza.app.domain.model.InterestPrincipalBasis = com.daraza.app.domain.model.InterestPrincipalBasis.REMAINING_PRINCIPAL,
        projectionDate: LocalDate? = null,
    ): DomainResult<com.daraza.app.domain.model.RepaymentSimulation> = atomic {
        val snapshot = load(request.loanId).let { if (it is DomainResult.Failure) return@atomic it else (it as DomainResult.Success).value }
        val at = nextRecordedAt(request.loanId)
        LoanOperations.simulateRepayment(snapshot, request.amount, request.repaymentDate, today(), at.plusMillis(1), principalBasis, projectionDate)
    }

    private suspend fun reverseInside(repaymentId: String, reason: String): DomainResult<Repayment> {
        val entity = repayments.get(repaymentId) ?: return DomainError.RepaymentNotFound(repaymentId).asFailure()
        if (entity.reversedAt != null) return DomainError.RepaymentAlreadyReversed(repaymentId).asFailure()
        if (reason.isBlank()) return DomainError.ReversalNotAllowed("a reason is required").asFailure()
        val snap = when (val s = load(entity.loanId)) {
            is DomainResult.Failure -> return s
            is DomainResult.Success -> s.value
        }
        LoanOperations.checkReversible(snap, repaymentId)?.let { return it.asFailure() }
        val at = nextRecordedAt(entity.loanId)
        if (repayments.markReversed(repaymentId, at.toEpochMilli()) != 1) return DomainError.RepaymentAlreadyReversed(repaymentId).asFailure()
        reverseLedger(snap.loan, repaymentId, "repayment:$repaymentId", reason, at)
        finish(entity.loanId, at)
        return repayments.get(repaymentId)!!.toDomain(snap.loan.currencyCode).asSuccess()
    }

    suspend fun reverseRepayment(repaymentId: String, reason: String): DomainResult<Repayment> = atomic { reverseInside(repaymentId, reason) }

    suspend fun replaceRepayment(repaymentId: String, replacement: NewRepayment, reason: String): DomainResult<Repayment> = atomic {
        replacement.id?.let { clientId ->
            val stored = repayments.get(clientId)
            if (stored != null) { // already replaced by this very request
                val currency = loans.get(stored.loanId)?.currencyCode ?: Money.DEFAULT_CURRENCY
                return@atomic stored.toDomain(currency).asSuccess()
            }
        }
        val old = repayments.get(repaymentId) ?: return@atomic DomainError.RepaymentNotFound(repaymentId).asFailure()
        if (old.loanId != replacement.loanId) return@atomic DomainError.ReversalNotAllowed("a replacement must belong to the same loan").asFailure()
        reverseInside(repaymentId, reason).let { if (it is DomainResult.Failure) return@atomic it }
        val snap = load(replacement.loanId).let { if (it is DomainResult.Failure) return@atomic it else (it as DomainResult.Success).value }
        recordInside(snap, replacement)
    }

    suspend fun getRepayments(loanId: String, includeReversed: Boolean): DomainResult<List<Repayment>> = atomic {
        val loan = loans.get(loanId) ?: return@atomic DomainError.LoanNotFound(loanId).asFailure()
        repayments.forLoan(loanId).map { it.toDomain(loan.currencyCode) }.filter { includeReversed || !it.isReversed }.asSuccess()
    }

    // ------------------------------------------------------------------ adjustments

    suspend fun adjustInterest(loanId: String, amount: Money, date: LocalDate, reason: String): DomainResult<FinancialTransaction> = atomic {
        val snap = load(loanId).let { if (it is DomainResult.Failure) return@atomic it else (it as DomainResult.Success).value }
        val at = nextRecordedAt(loanId)
        val txId = ids.newId()
        val prepared = when (val r = LoanOperations.prepareAdjustment(snap, txId, amount, date, reason, at, today())) {
            is DomainResult.Failure -> return@atomic r
            is DomainResult.Success -> r.value
        }
        val loan = snap.loan
        postInterest(loan, txId, date, prepared.eventResult.interestGenerated, prepared.eventResult.capitalizedGenerated, at)
        append(
            loan, TransactionType.ADJUSTMENT, amount.amountInPaise, date, at, reason.trim(), "adjustment:$txId", id = txId,
            metadata = mapOf(LedgerMeta.KIND to LedgerMeta.KIND_INTEREST),
        )
        finish(loanId, at)
        ledger.get(txId)!!.toDomain(loan.currencyCode).asSuccess()
    }

    suspend fun reverseAdjustment(transactionId: String, reason: String): DomainResult<FinancialTransaction> = atomic {
        val tx = ledger.get(transactionId) ?: return@atomic DomainError.ReversalNotAllowed("unknown transaction").asFailure()
        if (tx.transactionType != TransactionType.ADJUSTMENT.name || MetadataCodec.decode(tx.metadata)[LedgerMeta.KIND] != LedgerMeta.KIND_INTEREST) {
            return@atomic DomainError.ReversalNotAllowed("only interest adjustments can be reversed here").asFailure()
        }
        if (reason.isBlank()) return@atomic DomainError.ReversalNotAllowed("a reason is required").asFailure()
        val snap = load(tx.loanId).let { if (it is DomainResult.Failure) return@atomic it else (it as DomainResult.Success).value }
        LoanOperations.checkReversible(snap, transactionId)?.let { return@atomic it.asFailure() }
        val at = nextRecordedAt(tx.loanId)
        reverseLedger(snap.loan, transactionId, "adjustment:$transactionId", reason, at)
        finish(tx.loanId, at)
        val reversal = ledger.findByKey("reversal:$transactionId")!!
        reversal.toDomain(snap.loan.currencyCode).asSuccess()
    }

    // ------------------------------------------------------------------ status + ledger reads

    suspend fun refreshStatus(loanId: String, asOf: LocalDate): DomainResult<Loan> = atomic {
        val snap = load(loanId).let { if (it is DomainResult.Failure) return@atomic it else (it as DomainResult.Success).value }
        val loan = snap.loan
        val balance = balanceOrThrow(snap, maxOf(asOf, loan.lendingDate))
        val at = nextRecordedAt(loanId)
        postLifecycleEvents(snap, maxOf(asOf, loan.lendingDate), at)
        if (balance.status.name == loan.status.name) return@atomic loan.asSuccess()
        val updated = loans.get(loanId)!!.copy(status = balance.status.name, updatedAt = at.toEpochMilli(), version = loan.version + 1)
        loans.update(updated)
        updated.toDomain().asSuccess()
    }

    suspend fun getTransactions(loanId: String): DomainResult<List<FinancialTransaction>> = atomic {
        val loan = loans.get(loanId) ?: return@atomic DomainError.LoanNotFound(loanId).asFailure()
        ledger.forLoan(loanId).map { it.toDomain(loan.currencyCode) }.asSuccess()
    }

    internal object LedgerMeta {
        const val KIND = "kind"
        const val KIND_INTEREST = "INTEREST"
        const val KIND_TERMS_EDIT = "TERMS_EDIT"
        const val REASON = "reason"
        const val REVERSED_TYPE = "reversedType"
        const val THROUGH = "through"
        const val ENTRY = "entry"
    }
}

