package com.daraza.app.data

import android.database.sqlite.SQLiteException
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.daraza.app.domain.error.DomainError
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.error.errorOrNull
import com.daraza.app.domain.error.getOrThrow
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.NewBorrower
import com.daraza.app.domain.model.NewLoan
import com.daraza.app.domain.model.NewRepayment
import com.daraza.app.domain.model.PaymentMethod
import com.daraza.app.domain.model.RepaymentAllocation
import com.daraza.app.domain.model.TransactionType
import com.daraza.app.domain.repository.LoanEdit
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** Repository behaviour against real SQLite: foreign keys, atomicity, audit ledger, reversals, lifecycle. */
@RunWith(AndroidJUnit4::class)
class LendingRepositoryTest : LendingTestBase() {

    private fun types(loanId: String) = run { repos.loans.getTransactions(loanId).getOrThrow() }.map { it.type }

    // ======================================================== borrowers
    @Test fun borrowerIsStoredTrimmedWithStableUuidStyleId() {
        val b = run { repos.borrowers.createBorrower(NewBorrower("  Rahul  ", phoneNumber = " ", email = null)).getOrThrow() }
        assertEquals("Rahul", b.name)
        assertNull(b.phoneNumber)
        assertFalse(b.isArchived)
        assertEquals(b, run { repos.borrowers.getBorrower(b.id).getOrThrow() })
    }

    @Test fun duplicateNamesAreAllowedAndStayDistinct() {
        val a = borrower("Rahul"); val b = borrower("Rahul")
        assertTrue(a.id != b.id)
        assertEquals(2, run { repos.borrowers.observeBorrowers().first() }.size)
    }

    @Test fun emptyNameIsRejectedAndNothingIsWritten() {
        assertError(DomainError.InvalidBorrower::class.java, run { repos.borrowers.createBorrower(NewBorrower("  ")) })
        assertEquals(0, count("borrowers"))
    }

    @Test fun archivingHidesTheBorrowerButKeepsEveryRecord() {
        val loan = loan()
        repay(loan.id, 1_000, "2027-02-01").getOrThrow()
        run { repos.borrowers.archiveBorrower(loan.borrowerId).getOrThrow() }

        assertEquals(0, run { repos.borrowers.observeBorrowers().first() }.size)
        assertEquals(1, run { repos.borrowers.observeBorrowers(includeArchived = true).first() }.size)
        assertTrue(run { repos.borrowers.getBorrower(loan.borrowerId).getOrThrow() }.isArchived)
        assertEquals(1, run { repos.loans.observeLoansForBorrower(loan.borrowerId).first() }.size)
        assertEquals(1, run { repos.repayments.getRepayments(loan.id).getOrThrow() }.size)
        assertTrue(types(loan.id).contains(TransactionType.REPAYMENT_RECEIVED))
        assertEquals(rs(9_400), balance(loan.id, "2027-02-01").outstandingPrincipal.amountInPaise) // ₹1,000 = ₹400 interest + ₹600 principal
    }

    @Test fun anArchivedBorrowerCannotReceiveNewLoansUntilRestored() {
        val b = borrower()
        val c = run { repos.interest.createConfiguration(config()).getOrThrow() }
        run { repos.borrowers.archiveBorrower(b.id).getOrThrow() }
        assertError(DomainError.BorrowerArchived::class.java, run { repos.loans.createLoan(NewLoan(b.id, Money(rs(100)), d("2027-01-01"), LoanType.OPEN_ENDED, null, c.id)) })
        run { repos.borrowers.unarchiveBorrower(b.id).getOrThrow() }
        run { repos.loans.createLoan(NewLoan(b.id, Money(rs(100)), d("2027-01-01"), LoanType.OPEN_ENDED, null, c.id)).getOrThrow() }
    }

    @Test fun aBorrowerWithLoansCannotBePhysicallyDeleted() {
        val loan = loan()
        try {
            db.openHelper.writableDatabase.execSQL("DELETE FROM borrowers WHERE id = ?", arrayOf(loan.borrowerId))
            fail("deleting a borrower that has loans must be rejected by the foreign key")
        } catch (_: SQLiteException) { /* expected: FOREIGN KEY constraint failed */ }
        assertEquals(1, count("borrowers"))
    }

    @Test fun unknownBorrowerIsReportedNotThrown() =
        assertError(DomainError.BorrowerNotFound::class.java, run { repos.borrowers.getBorrower("nope") })

    // ======================================================== referential integrity
    @Test fun aLoanCannotReferenceAMissingBorrower() {
        val c = run { repos.interest.createConfiguration(config()).getOrThrow() }
        assertError(DomainError.BorrowerNotFound::class.java, run { repos.loans.createLoan(NewLoan("ghost", Money(rs(100)), d("2027-01-01"), LoanType.OPEN_ENDED, null, c.id)) })
        assertEquals(0, count("loans"))
    }

    @Test fun rawForeignKeyViolationsAreRejectedByTheDatabase() {
        try {
            db.openHelper.writableDatabase.execSQL(
                "INSERT INTO loans (id, borrower_id, principal_paise, currency_code, lending_date, loan_type, maturity_date, interest_configuration_id, status, notes, created_at, updated_at, version) " +
                    "VALUES ('x','ghost',100,'INR','2027-01-01','OPEN_ENDED',NULL,'ghost-cfg','ACTIVE',NULL,0,0,0)",
            )
            fail("foreign keys must be enforced")
        } catch (_: SQLiteException) { /* expected */ }
        assertEquals(0, count("loans"))
    }

    @Test fun aLoanCannotBeDeletedWhileRepaymentsExist() {
        val loan = loan(); repay(loan.id, 100, "2027-02-01").getOrThrow()
        try { db.openHelper.writableDatabase.execSQL("DELETE FROM loans WHERE id = ?", arrayOf(loan.id)); fail() } catch (_: SQLiteException) { }
        assertEquals(1, count("loans"))
    }

    @Test fun aConfigurationInUseCannotBeDeletedOrEdited() {
        val loan = loan()
        try { db.openHelper.writableDatabase.execSQL("DELETE FROM interest_configurations WHERE id = ?", arrayOf(loan.interestConfigurationId)); fail() } catch (_: SQLiteException) { }
        val cfg = run { repos.interest.getConfiguration(loan.interestConfigurationId).getOrThrow() }
        assertError(DomainError.InterestConfigurationInUse::class.java, run { repos.interest.updateConfiguration(cfg.copy(rate = java.math.BigDecimal("9"))) })
    }

    @Test fun anUnusedConfigurationCanBeEdited() {
        val c = run { repos.interest.createConfiguration(config()).getOrThrow() }
        val edited = run { repos.interest.updateConfiguration(c.copy(rate = java.math.BigDecimal("5"))).getOrThrow() }
        assertEquals(java.math.BigDecimal("5"), run { repos.interest.getConfiguration(c.id).getOrThrow() }.rate)
        assertEquals(edited.createdAt, c.createdAt)
    }

    @Test fun invalidConfigurationsAreRejectedBeforeSaving() {
        assertError(DomainError.InvalidInterestConfiguration::class.java,
            run { repos.interest.createConfiguration(config().copy(compoundingFrequency = CompoundingFrequency.MONTHLY)) })
        assertEquals(0, count("interest_configurations"))
    }

    @Test fun ratesAreStoredExactlyNeverAsFloatingPoint() {
        val c = run { repos.interest.createConfiguration(config(rate = "0.000001")).getOrThrow() }
        assertEquals(java.math.BigDecimal("0.000001"), run { repos.interest.getConfiguration(c.id).getOrThrow() }.rate)
        db.openHelper.readableDatabase.query("SELECT rate, typeof(rate) FROM interest_configurations").use {
            it.moveToFirst(); assertEquals("0.000001", it.getString(0)); assertEquals("text", it.getString(1))
        }
    }

    // ======================================================== loans
    @Test fun creatingALoanWritesTheLoanLinkAndLedgerAtomically() {
        val loan = loan()
        assertEquals(LoanStatus.ACTIVE, loan.status)
        assertEquals(0, loan.version)
        assertEquals(1, count("loans")); assertEquals(1, count("loan_interest_configurations"))
        val ledger = run { repos.loans.getTransactions(loan.id).getOrThrow() }
        assertEquals(listOf(TransactionType.LOAN_CREATED), ledger.map { it.type })
        assertEquals(rs(10_000), ledger.single().amount.amountInPaise)
        assertEquals(d("2027-01-01"), ledger.single().effectiveDate)
    }

    @Test fun moneyIsStoredAsIntegerPaise() {
        val loan = loan(principalRupees = 25_500)
        db.openHelper.readableDatabase.query("SELECT principal_paise, typeof(principal_paise) FROM loans").use {
            it.moveToFirst(); assertEquals(2_550_000L, it.getLong(0)); assertEquals("integer", it.getString(1))
        }
        assertEquals(Money(2_550_000), loan.principal)
    }

    @Test fun invalidLoansAreRejectedAndLeaveNoPartialRows() {
        val b = borrower(); val c = run { repos.interest.createConfiguration(config()).getOrThrow() }
        assertError(DomainError.InvalidLoanAmount::class.java, run { repos.loans.createLoan(NewLoan(b.id, Money(0), d("2027-01-01"), LoanType.OPEN_ENDED, null, c.id)) })
        assertError(DomainError.InvalidLoanAmount::class.java, run { repos.loans.createLoan(NewLoan(b.id, Money(-5), d("2027-01-01"), LoanType.OPEN_ENDED, null, c.id)) })
        assertError(DomainError.InvalidMaturityDate::class.java, run { repos.loans.createLoan(NewLoan(b.id, Money(100), d("2027-01-01"), LoanType.FIXED_TERM, null, c.id)) })
        assertError(DomainError.InvalidMaturityDate::class.java, run { repos.loans.createLoan(NewLoan(b.id, Money(100), d("2027-01-01"), LoanType.FIXED_TERM, d("2027-01-01"), c.id)) })
        assertError(DomainError.InterestConfigurationNotFound::class.java, run { repos.loans.createLoan(NewLoan(b.id, Money(100), d("2027-01-01"), LoanType.OPEN_ENDED, null, "missing")) })
        assertEquals(0, count("loans")); assertEquals(0, count("financial_transactions"))
    }

    @Test fun anInitialConfigurationMustStartOnTheLendingDate() {
        val b = borrower(); val c = run { repos.interest.createConfiguration(config(lending = "2027-02-01")).getOrThrow() }
        assertError(DomainError.InvalidInterestConfiguration::class.java, run { repos.loans.createLoan(NewLoan(b.id, Money(100), d("2027-01-01"), LoanType.OPEN_ENDED, null, c.id)) })
    }

    @Test fun fixedTermAndOpenEndedLoansBothWork() {
        val fixed = loan(type = LoanType.FIXED_TERM, maturity = "2027-04-01")
        val open = loan()
        assertEquals(d("2027-04-01"), fixed.maturityDate)
        assertNull(open.maturityDate)
        assertEquals(2, run { repos.loans.observeLoans().first() }.size)
    }

    @Test fun balanceComesFromTheCentralEngine() {
        val loan = loan()
        val b = balance(loan.id, "2027-02-01")
        assertEquals(40_000L, b.totalInterest.amountInPaise)
        assertEquals(rs(10_000) + 40_000L, b.totalOutstanding.amountInPaise)
    }

    @Test fun draftLoansAccrueNothingAndAcceptNoRepaymentsUntilActivated() {
        val b = borrower(); val c = run { repos.interest.createConfiguration(config()).getOrThrow() }
        val draft = run { repos.loans.createLoan(NewLoan(b.id, Money(rs(100)), d("2027-01-01"), LoanType.OPEN_ENDED, null, c.id, status = LoanStatus.DRAFT)).getOrThrow() }
        assertEquals(0L, balance(draft.id, "2027-03-01").totalInterest.amountInPaise)
        assertError(DomainError.LoanNotActive::class.java, repay(draft.id, 10, "2027-02-01"))
        run { repos.loans.activateLoan(draft.id).getOrThrow() }
        assertEquals(LoanStatus.ACTIVE, run { repos.loans.getLoan(draft.id).getOrThrow() }.status)
        repay(draft.id, 10, "2027-02-01").getOrThrow()
    }

    @Test fun editingAndCancellingBeforeAnyRepayment() {
        val loan = loan()
        val edited = run { repos.loans.updateLoan(LoanEdit(loan.id, loan.version, Money(rs(12_000)), LoanType.OPEN_ENDED, null, " renewed ")).getOrThrow() }
        assertEquals(rs(12_000), edited.principal.amountInPaise)
        assertEquals("renewed", edited.notes)
        assertEquals(loan.version + 1, edited.version)
        assertTrue(run { repos.loans.getTransactions(loan.id).getOrThrow() }.any { it.type == TransactionType.ADJUSTMENT && it.metadata["kind"] == "TERMS_EDIT" })
        assertEquals(40_000L + 8_000L, balance(loan.id, "2027-02-01").totalInterest.amountInPaise) // 4% of 12,000 = 480

        val cancelled = run { repos.loans.cancelLoan(loan.id, "created by mistake").getOrThrow() }
        assertEquals(LoanStatus.CANCELLED, cancelled.status)
        assertTrue(types(loan.id).contains(TransactionType.REVERSAL))
        assertEquals(0L, balance(loan.id, "2027-06-01").totalOutstanding.amountInPaise)
        assertError(DomainError.LoanNotActive::class.java, repay(loan.id, 10, "2027-02-01"))
    }

    @Test fun financialTermsAreLockedOnceARepaymentExists() {
        val loan = loan(); repay(loan.id, 100, "2027-02-01").getOrThrow()
        val current = run { repos.loans.getLoan(loan.id).getOrThrow() }
        assertError(DomainError.LoanHasFinancialHistory::class.java, run { repos.loans.updateLoan(LoanEdit(loan.id, current.version, Money(rs(1)), LoanType.OPEN_ENDED, null, null)) })
        // notes are still editable
        run { repos.loans.updateLoan(LoanEdit(loan.id, current.version, current.principal, current.loanType, current.maturityDate, "note")).getOrThrow() }
        assertError(DomainError.LoanHasFinancialHistory::class.java, run { repos.loans.cancelLoan(loan.id, "x") })
    }

    @Test fun staleVersionsAreRejected() {
        val loan = loan()
        run { repos.loans.updateLoan(LoanEdit(loan.id, loan.version, loan.principal, loan.loanType, loan.maturityDate, "first")).getOrThrow() }
        assertError(DomainError.ConcurrentModification::class.java,
            run { repos.loans.updateLoan(LoanEdit(loan.id, loan.version, loan.principal, loan.loanType, loan.maturityDate, "second")) })
    }

    // ======================================================== repayments
    @Test fun scenario3PriyaRepaymentIsAllocatedInterestFirstAndRecordedPermanently() {
        val loan = loan(principalRupees = 10_000, rate = "4")
        val r = repay(loan.id, 2_000, "2027-02-01").getOrThrow()
        assertEquals(40_000L, r.allocationToInterest.amountInPaise)      // ₹400 interest
        assertEquals(160_000L, r.allocationToPrincipal.amountInPaise)    // ₹1,600 principal
        assertEquals(rs(2_000), r.amount.amountInPaise)

        val b = balance(loan.id, "2027-02-01")
        assertEquals(rs(8_400), b.outstandingPrincipal.amountInPaise)
        assertEquals(0L, b.totalInterest.amountInPaise)
        assertEquals(33_600L, balance(loan.id, "2027-03-01").totalInterest.amountInPaise) // 4% of 8,400

        val stored = run { repos.repayments.getRepayments(loan.id).getOrThrow() }.single()
        assertEquals(r.allocationToInterest, stored.allocationToInterest)
        assertEquals(PaymentMethod.UPI, stored.paymentMethod)
    }

    @Test fun repaymentWritesTheLedgerInOrder() {
        val loan = loan()
        repay(loan.id, 2_000, "2027-02-01").getOrThrow()
        val ledger = run { repos.loans.getTransactions(loan.id).getOrThrow() }
        assertEquals(listOf(TransactionType.LOAN_CREATED, TransactionType.INTEREST_ACCRUED, TransactionType.REPAYMENT_RECEIVED), ledger.map { it.type })
        assertEquals(40_000L, ledger[1].amount.amountInPaise)
        assertEquals(rs(2_000), ledger[2].amount.amountInPaise)
        assertEquals("40000", ledger[2].metadata["interestPaise"])
        assertEquals("160000", ledger[2].metadata["principalPaise"])
        // effective date is the real-world date; recordedAt is when it was entered (strictly increasing)
        assertEquals(d("2027-02-01"), ledger[2].effectiveDate)
        assertTrue(ledger[2].recordedAt.isAfter(ledger[0].recordedAt))
    }

    @Test fun allocationPolicyComesFromTheConfiguration() {
        val l = loan(allocation = RepaymentAllocation.PRINCIPAL_FIRST)
        val r = repay(l.id, 3_000, "2027-02-01").getOrThrow()
        assertEquals(0L, r.allocationToInterest.amountInPaise)
        assertEquals(rs(3_000), r.allocationToPrincipal.amountInPaise)
        assertEquals(40_000L, balance(l.id, "2027-02-01").totalInterest.amountInPaise)

        val p = loan(allocation = RepaymentAllocation.PROPORTIONAL)
        val pr = repay(p.id, 2_000, "2027-02-01").getOrThrow()
        assertEquals(7_692L, pr.allocationToInterest.amountInPaise)
    }

    @Test fun rejectedRepaymentsWriteNothing() {
        val loan = loan()
        val before = count("financial_transactions")
        assertError(DomainError.RepaymentExceedsBalance::class.java, repay(loan.id, 10_401, "2027-02-01"))
        assertError(DomainError.InvalidRepaymentAmount::class.java, repayPaise(loan.id, 0, "2027-02-01"))
        assertError(DomainError.InvalidRepaymentAmount::class.java, repayPaise(loan.id, -100, "2027-02-01"))
        assertError(DomainError.DateBeforeLendingDate::class.java, repay(loan.id, 10, "2026-12-31"))
        assertError(DomainError.DateInFuture::class.java, repay(loan.id, 10, "2028-01-01"))
        assertError(DomainError.LoanNotFound::class.java, repay("ghost", 10, "2027-02-01"))
        assertEquals(0, count("repayments"))
        assertEquals(before, count("financial_transactions"))
    }

    @Test fun repaymentsMustNotPrecedeAnExistingOne() {
        val loan = loan()
        repay(loan.id, 100, "2027-03-01").getOrThrow()
        assertError(DomainError.OutOfOrderEntry::class.java, repay(loan.id, 100, "2027-02-01"))
        repay(loan.id, 100, "2027-03-01").getOrThrow() // same date is fine
    }

    @Test fun aFailureHalfWayThroughRollsBackTheWholeRepayment() {
        val loan = loan()
        val ledgerBefore = count("financial_transactions")
        // ids used so far: loan(id-1: borrower, id-2: ledger LOAN_CREATED, id-3: loan) -> force the NEXT repayment's
        // ledger id to collide with an existing ledger row, so the failure happens AFTER the repayment row was inserted.
        val existingLedgerId = run { repos.loans.getTransactions(loan.id).getOrThrow() }.single().id
        ids.force(ids.calls + 1, "repayment-id")   // repayment id
        ids.force(ids.calls + 2, existingLedgerId) // first ledger entry (INTEREST_ACCRUED) collides
        val result = repay(loan.id, 1_000, "2027-02-01")
        assertError(DomainError.DuplicateTransaction::class.java, result)
        assertEquals("the repayment row must be rolled back", 0, count("repayments"))
        assertEquals(ledgerBefore, count("financial_transactions"))
        // and the loan is still repayable afterwards
        repay(loan.id, 1_000, "2027-02-01").getOrThrow()
    }

    @Test fun duplicateTransactionIdsAreRejected() {
        val loan = loan()
        val existing = run { repos.loans.getTransactions(loan.id).getOrThrow() }.single().id
        ids.force(ids.calls + 2, existing)
        assertError(DomainError.DuplicateTransaction::class.java, repay(loan.id, 100, "2027-02-01"))
    }

    // ======================================================== reversal and replacement
    @Test fun onlyTheMostRecentRepaymentCanBeReversedAndTheLedgerKeepsBothSides() {
        val loan = loan()
        val r1 = repay(loan.id, 1_000, "2027-02-01").getOrThrow()
        val r2 = repay(loan.id, 1_000, "2027-03-01").getOrThrow()
        assertError(DomainError.ReversalNotAllowed::class.java, run { repos.repayments.reverseRepayment(r1.id, "typo") })
        assertError(DomainError.ReversalNotAllowed::class.java, run { repos.repayments.reverseRepayment(r2.id, "  ") })

        val reversed = run { repos.repayments.reverseRepayment(r2.id, "wrong amount").getOrThrow() }
        assertNotNull(reversed.reversedAt)
        // balance as if r2 never happened
        assertEquals(rs(10_000) - r1.allocationToPrincipal.amountInPaise, balance(loan.id, "2027-03-01").outstandingPrincipal.amountInPaise)

        val ledger = run { repos.loans.getTransactions(loan.id).getOrThrow() }
        val repaymentTx = ledger.last { it.type == TransactionType.REPAYMENT_RECEIVED }
        val reversals = ledger.filter { it.type == TransactionType.REVERSAL }
        assertTrue("reversal must point at the repayment entry", reversals.any { it.relatedTransactionId == repaymentTx.id })
        assertEquals("history is never deleted", 2, ledger.count { it.type == TransactionType.REPAYMENT_RECEIVED })
        assertEquals("reason is recorded", "wrong amount", reversals.first().metadata["reason"])

        assertError(DomainError.RepaymentAlreadyReversed::class.java, run { repos.repayments.reverseRepayment(r2.id, "again") })
        // r1 is now the latest active entry and can be reversed
        run { repos.repayments.reverseRepayment(r1.id, "second thoughts").getOrThrow() }
        assertEquals(rs(10_000), balance(loan.id, "2027-03-01").outstandingPrincipal.amountInPaise)
        assertEquals(80_000L, balance(loan.id, "2027-03-01").totalInterest.amountInPaise)
    }

    @Test fun replacingARepaymentIsAnAuditedReversalPlusANewEntry() {
        val loan = loan()
        val wrong = repay(loan.id, 1_000, "2027-02-01").getOrThrow()
        val fixed = run { repos.repayments.replaceRepayment(wrong.id, NewRepayment(loan.id, Money(rs(2_000)), d("2027-02-01"), PaymentMethod.CASH), "amount was 2000").getOrThrow() }
        assertEquals(rs(2_000), fixed.amount.amountInPaise)
        val all = run { repos.repayments.getRepayments(loan.id).getOrThrow() }
        assertEquals(2, all.size); assertTrue(all[0].isReversed); assertFalse(all[1].isReversed)
        assertEquals(rs(8_400), balance(loan.id, "2027-02-01").outstandingPrincipal.amountInPaise)
        assertEquals(1, run { repos.repayments.getRepayments(loan.id, includeReversed = false).getOrThrow() }.size)
    }

    @Test fun aFailedReplacementLeavesTheOriginalIntact() {
        val loan = loan()
        val original = repay(loan.id, 1_000, "2027-02-01").getOrThrow()
        val result = run { repos.repayments.replaceRepayment(original.id, NewRepayment(loan.id, Money(rs(99_999)), d("2027-02-01")), "too much") }
        assertError(DomainError.RepaymentExceedsBalance::class.java, result)
        assertFalse(run { repos.repayments.getRepayments(loan.id).getOrThrow() }.single().isReversed)
    }

    // ======================================================== audit protection in the database itself
    @Test fun theLedgerRejectsUpdatesAndDeletes() {
        val loan = loan()
        val id = run { repos.loans.getTransactions(loan.id).getOrThrow() }.single().id
        try { db.openHelper.writableDatabase.execSQL("UPDATE financial_transactions SET amount_paise = 1 WHERE id = ?", arrayOf(id)); fail("UPDATE must be blocked") } catch (_: SQLiteException) { }
        try { db.openHelper.writableDatabase.execSQL("DELETE FROM financial_transactions WHERE id = ?", arrayOf(id)); fail("DELETE must be blocked") } catch (_: SQLiteException) { }
        assertEquals(rs(10_000), run { repos.loans.getTransactions(loan.id).getOrThrow() }.single().amount.amountInPaise)
    }

    @Test fun aRecordedRepaymentCannotBeEditedOrDeletedOrReversedTwiceAtSqlLevel() {
        val loan = loan(); val r = repay(loan.id, 1_000, "2027-02-01").getOrThrow()
        val sql = db.openHelper.writableDatabase
        try { sql.execSQL("UPDATE repayments SET amount_paise = 1 WHERE id = ?", arrayOf(r.id)); fail("amount edit must be blocked") } catch (_: SQLiteException) { }
        try { sql.execSQL("UPDATE repayments SET allocation_to_interest_paise = 0 WHERE id = ?", arrayOf(r.id)); fail("allocation edit must be blocked") } catch (_: SQLiteException) { }
        try { sql.execSQL("DELETE FROM repayments WHERE id = ?", arrayOf(r.id)); fail("delete must be blocked") } catch (_: SQLiteException) { }
        run { repos.repayments.reverseRepayment(r.id, "ok").getOrThrow() }
        try { sql.execSQL("UPDATE repayments SET reversed_at = 5 WHERE id = ?", arrayOf(r.id)); fail("re-reversal must be blocked") } catch (_: SQLiteException) { }
        assertEquals(r.allocationToInterest, run { repos.repayments.getRepayments(loan.id).getOrThrow() }.single().allocationToInterest)
    }

    // ======================================================== settlement and lifecycle
    @Test fun settlementPaysTheExactTotalAndClosesTheLoan() {
        val loan = loan()
        val r = run { repos.loans.settleLoan(loan.id, d("2027-02-01"), PaymentMethod.CASH).getOrThrow() }
        assertEquals(rs(10_000) + 40_000L, r.amount.amountInPaise)
        assertEquals(LoanStatus.SETTLED, run { repos.loans.getLoan(loan.id).getOrThrow() }.status)
        assertEquals(0L, balance(loan.id, "2027-06-01").totalOutstanding.amountInPaise)
        assertTrue(types(loan.id).contains(TransactionType.LOAN_SETTLED))
        assertError(DomainError.LoanAlreadySettled::class.java, run { repos.loans.settleLoan(loan.id, d("2027-03-01")) })
        assertError(DomainError.LoanAlreadySettled::class.java, repay(loan.id, 1, "2027-03-01"))
    }

    @Test fun payingTheExactBalanceAlsoSettles() {
        val loan = loan()
        repayPaise(loan.id, rs(10_000) + 40_000, "2027-02-01").getOrThrow()
        assertEquals(LoanStatus.SETTLED, run { repos.loans.getLoan(loan.id).getOrThrow() }.status)
    }

    @Test fun reversingTheSettlingRepaymentReopensTheLoan() {
        val loan = loan()
        val r = run { repos.loans.settleLoan(loan.id, d("2027-02-01")).getOrThrow() }
        run { repos.repayments.reverseRepayment(r.id, "bounced").getOrThrow() }
        assertEquals(LoanStatus.ACTIVE, run { repos.loans.getLoan(loan.id).getOrThrow() }.status)
        val ledger = run { repos.loans.getTransactions(loan.id).getOrThrow() }
        val settled = ledger.single { it.type == TransactionType.LOAN_SETTLED }
        assertTrue(ledger.any { it.type == TransactionType.REVERSAL && it.relatedTransactionId == settled.id })
        assertEquals(rs(10_000) + 40_000L, balance(loan.id, "2027-02-01").totalOutstanding.amountInPaise)
    }

    @Test fun aLoanIsNeverSettledJustBecauseItsMaturityDatePassed() {
        val loan = loan(type = LoanType.FIXED_TERM, maturity = "2027-04-01")
        val refreshed = run { repos.loans.refreshLoanStatus(loan.id, today).getOrThrow() } // 9 months after maturity
        assertEquals(LoanStatus.OVERDUE, refreshed.status)
        assertTrue(balance(loan.id, "2027-12-31").totalOutstanding.amountInPaise > rs(10_000))
    }

    @Test fun maturedAndOverdueEventsAreWrittenOnceWithTheirEffectiveDates() {
        val loan = loan(principalRupees = 30_000, type = LoanType.FIXED_TERM, maturity = "2027-04-01")
        assertEquals(LoanStatus.ACTIVE, run { repos.loans.refreshLoanStatus(loan.id, d("2027-03-31")).getOrThrow() }.status)
        assertEquals(LoanStatus.MATURED, run { repos.loans.refreshLoanStatus(loan.id, d("2027-04-01")).getOrThrow() }.status)
        assertEquals(LoanStatus.OVERDUE, run { repos.loans.refreshLoanStatus(loan.id, d("2027-04-02")).getOrThrow() }.status)
        run { repos.loans.refreshLoanStatus(loan.id, d("2027-06-01")).getOrThrow() } // repeating must not duplicate
        run { repos.loans.refreshLoanStatus(loan.id, d("2027-06-01")).getOrThrow() }

        val ledger = run { repos.loans.getTransactions(loan.id).getOrThrow() }
        val matured = ledger.filter { it.type == TransactionType.LOAN_MATURED }
        val overdue = ledger.filter { it.type == TransactionType.LOAN_OVERDUE }
        assertEquals(1, matured.size); assertEquals(1, overdue.size)
        assertEquals(d("2027-04-01"), matured.single().effectiveDate)
        assertEquals(rs(30_000) + 360_000L, matured.single().amount.amountInPaise)
        assertEquals(d("2027-04-02"), overdue.single().effectiveDate)
    }

    @Test fun maturedLoansFullyPaidOnTheDayDoNotBecomeOverdue() {
        val loan = loan(principalRupees = 30_000, type = LoanType.FIXED_TERM, maturity = "2027-04-01")
        run { repos.loans.settleLoan(loan.id, d("2027-04-01")).getOrThrow() }
        assertEquals(LoanStatus.SETTLED, run { repos.loans.getLoan(loan.id).getOrThrow() }.status)
        assertFalse(types(loan.id).contains(TransactionType.LOAN_OVERDUE))
    }

    // ======================================================== rate changes and adjustments
    @Test fun aRateChangeAppliesOnlyFromItsEffectiveDateAndIsRecorded() {
        val loan = loan()
        val v1 = balance(loan.id, "2027-03-01").totalInterest.amountInPaise // 2 months at 4%
        assertEquals(80_000L, v1)
        run { repos.loans.changeInterestConfiguration(loan.id, config(rate = "6", lending = "2027-03-01")).getOrThrow() }
        assertEquals("interest before the change date is untouched", v1, balance(loan.id, "2027-03-01").totalInterest.amountInPaise)
        assertEquals(200_000L, balance(loan.id, "2027-05-01").totalInterest.amountInPaise) // + 2 months at 6%
        val change = run { repos.loans.getTransactions(loan.id).getOrThrow() }.single { it.type == TransactionType.INTEREST_RATE_CHANGED }
        assertEquals(d("2027-03-01"), change.effectiveDate)
        assertEquals("4", change.metadata["oldRate"]); assertEquals("6", change.metadata["newRate"])
        assertEquals(2, run { repos.loans.getInterestConfigurations(loan.id).getOrThrow() }.size)
        assertEquals(change.metadata["newConfigurationId"], run { repos.loans.getLoan(loan.id).getOrThrow() }.interestConfigurationId)
    }

    @Test fun aRateChangeCannotPrecedeExistingRepaymentsOrAlterStructure() {
        val loan = loan()
        repay(loan.id, 100, "2027-03-01").getOrThrow()
        assertError(DomainError.OutOfOrderEntry::class.java, run { repos.loans.changeInterestConfiguration(loan.id, config(rate = "6", lending = "2027-02-01")) })
        assertError(DomainError.InvalidInterestConfiguration::class.java,
            run { repos.loans.changeInterestConfiguration(loan.id, config(rate = "6", lending = "2027-04-01", comp = CompoundingFrequency.MONTHLY)) })
        assertError(DomainError.InvalidInterestConfiguration::class.java, run { repos.loans.changeInterestConfiguration(loan.id, config(rate = "6", lending = "2027-01-01")) })
        assertEquals(1, run { repos.loans.getInterestConfigurations(loan.id).getOrThrow() }.size)
    }

    @Test fun interestAdjustmentsNeedAReasonAndAreReversible() {
        val loan = loan()
        assertError(DomainError.InvalidAdjustment::class.java, run { repos.loans.recordInterestAdjustment(loan.id, Money(-10_000), d("2027-02-01"), " ") })
        assertError(DomainError.InvalidAdjustment::class.java, run { repos.loans.recordInterestAdjustment(loan.id, Money(-40_001), d("2027-02-01"), "too much") })
        val tx = run { repos.loans.recordInterestAdjustment(loan.id, Money(-10_000), d("2027-02-01"), "festival waiver").getOrThrow() }
        assertEquals(TransactionType.ADJUSTMENT, tx.type); assertEquals(-10_000L, tx.amount.amountInPaise); assertEquals("festival waiver", tx.description)
        assertEquals(30_000L, balance(loan.id, "2027-02-01").totalInterest.amountInPaise)
        val reversal = run { repos.loans.reverseInterestAdjustment(tx.id, "waiver withdrawn").getOrThrow() }
        assertEquals(TransactionType.REVERSAL, reversal.type); assertEquals(tx.id, reversal.relatedTransactionId)
        assertEquals(40_000L, balance(loan.id, "2027-02-01").totalInterest.amountInPaise)
    }

    @Test fun aWaiverThenAFullPaymentSettlesAnOpenEndedLoanManually() {
        val loan = loan()
        run { repos.loans.recordInterestAdjustment(loan.id, Money(-40_000), d("2027-02-01"), "interest forgiven").getOrThrow() }
        repay(loan.id, 10_000, "2027-02-01").getOrThrow()
        assertEquals(LoanStatus.SETTLED, run { repos.loans.getLoan(loan.id).getOrThrow() }.status)
    }

    @Test fun historicalBalanceCanBeReconstructedAsKnownAtAnEarlierMoment() {
        val loan = loan()
        val r = repay(loan.id, 1_000, "2027-02-01").getOrThrow()
        val beforeRecording = r.createdAt.minusMillis(1)
        val afterReversal = run { repos.repayments.reverseRepayment(r.id, "oops").getOrThrow() }.reversedAt!!
        assertEquals(rs(10_000), run { repos.loans.getLoanBalance(loan.id, d("2027-02-01"), beforeRecording).getOrThrow() }.outstandingPrincipal.amountInPaise)
        assertEquals(rs(9_400), run { repos.loans.getLoanBalance(loan.id, d("2027-02-01"), r.createdAt).getOrThrow() }.outstandingPrincipal.amountInPaise)
        assertEquals(rs(10_000), run { repos.loans.getLoanBalance(loan.id, d("2027-02-01"), afterReversal).getOrThrow() }.outstandingPrincipal.amountInPaise)
    }

    // ======================================================== compound loans through the repository
    @Test fun aCompoundLoanRepaymentAndBalanceMatchTheEngine() {
        val loan = loan(rate = "3", comp = CompoundingFrequency.MONTHLY)
        assertEquals(92_727L, balance(loan.id, "2027-04-01").totalInterest.amountInPaise)
        repayPaise(loan.id, 100_000, "2027-02-01").getOrThrow() // 300 interest + 700 principal
        assertEquals(rs(9_300), balance(loan.id, "2027-02-01").outstandingPrincipal.amountInPaise)
        assertEquals(56_637L, balance(loan.id, "2027-04-01").totalInterest.amountInPaise)
        val ledger = run { repos.loans.getTransactions(loan.id).getOrThrow() }
        assertTrue(ledger.any { it.type == TransactionType.INTEREST_CAPITALIZED && it.amount.amountInPaise == 30_000L })
    }

    // ======================================================== observation
    @Test fun repositoriesExposeFlowsThatReflectChanges() {
        val loan = loan()
        assertEquals(1, run { repos.loans.observeLoans().first() }.size)
        repay(loan.id, 100, "2027-02-01").getOrThrow()
        assertEquals(1, run { repos.repayments.observeRepayments(loan.id).first() }.size)
        assertEquals(3, run { repos.loans.observeTransactions(loan.id).first() }.size)
    }

    @Test fun rawErrorsNeverLeakAsExceptions() {
        // Even an impossible request returns a DomainError, not a thrown SQLite/arith exception.
        assertTrue(run { repos.loans.getLoanBalance("ghost", d("2027-01-01")) } is DomainResult.Failure)
        assertTrue(run { repos.loans.getTransactions("ghost").errorOrNull() } is DomainError.LoanNotFound)
    }
}
