package com.daraza.app.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.daraza.app.data.repository.RoomPortfolioRepository
import com.daraza.app.domain.error.DomainError
import com.daraza.app.domain.error.getOrThrow
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.NewBorrower
import com.daraza.app.domain.model.NewRepayment
import com.daraza.app.domain.model.PaymentMethod
import com.daraza.app.domain.model.RepaymentAllocation
import com.daraza.app.domain.model.TransactionType
import com.daraza.app.domain.repository.NewLoanRequest
import java.time.LocalDate
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Stage 3 repository additions and the live portfolio views, on real SQLite. */
@RunWith(AndroidJUnit4::class)
class PortfolioAndWorkflowTest : LendingTestBase() {
    private val portfolio get() = RoomPortfolioRepository(db)
    private val todayFlow get() = flowOf(today)

    private fun request(id: String, borrowerId: String, rupees: Long = 10_000, type: LoanType = LoanType.OPEN_ENDED, maturity: String? = null, rate: String = "4", lending: String = "2027-01-01") =
        NewLoanRequest(id, borrowerId, Money(rs(rupees)), d(lending), type, maturity?.let(::d), config(rate, lending))

    // ================================================== atomic, idempotent creation
    @Test fun createLoanWithConfigurationWritesEverythingInOneTransaction() {
        val b = borrower()
        val loan = run { repos.loans.createLoanWithConfiguration(request("req-1", b.id)).getOrThrow() }
        assertEquals("req-1", loan.id)
        assertEquals(1, count("interest_configurations")); assertEquals(1, count("loans"))
        assertEquals(1, count("loan_interest_configurations")); assertEquals(1, count("financial_transactions"))
        assertEquals(listOf(TransactionType.LOAN_CREATED), run { repos.loans.getTransactions(loan.id).getOrThrow() }.map { it.type })
    }

    @Test fun repeatingTheSameRequestNeverCreatesASecondLoan() {
        val b = borrower()
        val first = run { repos.loans.createLoanWithConfiguration(request("req-dup", b.id)).getOrThrow() }
        val again = run { repos.loans.createLoanWithConfiguration(request("req-dup", b.id)).getOrThrow() }
        assertEquals(first.id, again.id)
        assertEquals(1, count("loans")); assertEquals(1, count("interest_configurations")); assertEquals(1, count("financial_transactions"))
    }

    @Test fun aRequestIdReusedForADifferentLoanIsRejected() {
        val b = borrower()
        run { repos.loans.createLoanWithConfiguration(request("req-x", b.id, rupees = 10_000)).getOrThrow() }
        assertError(DomainError.DuplicateTransaction::class.java, run { repos.loans.createLoanWithConfiguration(request("req-x", b.id, rupees = 20_000)) })
        assertEquals(1, count("loans"))
    }

    @Test fun aFailedCreationLeavesNoConfigurationBehind() {
        val b = borrower()
        assertError(DomainError.BorrowerNotFound::class.java, run { repos.loans.createLoanWithConfiguration(request("r1", "ghost")) })
        assertError(DomainError.InvalidLoanAmount::class.java, run { repos.loans.createLoanWithConfiguration(request("r2", b.id, rupees = 0)) })
        assertError(DomainError.InvalidMaturityDate::class.java, run { repos.loans.createLoanWithConfiguration(request("r3", b.id, type = LoanType.FIXED_TERM, maturity = "2026-12-31")) })
        run { repos.borrowers.archiveBorrower(b.id).getOrThrow() }
        assertError(DomainError.BorrowerArchived::class.java, run { repos.loans.createLoanWithConfiguration(request("r4", b.id)) })
        assertEquals(0, count("interest_configurations")); assertEquals(0, count("loans")); assertEquals(0, count("financial_transactions"))
    }

    @Test fun anInvalidConfigurationIsRejectedBeforeAnythingIsWritten() {
        val b = borrower()
        val bad = request("r", b.id).copy(configuration = config(rate = "84")) // 84% a month is over the 1000% a year cap
        assertError(DomainError.InvalidInterestRate::class.java, run { repos.loans.createLoanWithConfiguration(bad) })
        assertEquals(0, count("interest_configurations"))
    }

    // ================================================== repayment preview
    @Test fun previewShowsTheAllocationWithoutSavingAnything() {
        val loan = loan()
        val before = count("repayments") to count("financial_transactions")
        val p = run { repos.repayments.previewRepayment(NewRepayment(loan.id, Money(rs(2_000)), d("2027-02-01"))).getOrThrow() }
        assertEquals(rs(10_000), p.outstandingPrincipalBefore.amountInPaise)
        assertEquals(40_000L, p.outstandingInterestBefore.amountInPaise)
        assertEquals(40_000L, p.toInterest.amountInPaise)
        assertEquals(160_000L, p.toPrincipal.amountInPaise)
        assertEquals(rs(8_400), p.remainingPrincipal.amountInPaise)
        assertEquals(0L, p.remainingInterest.amountInPaise)
        assertEquals(rs(8_400), p.remainingTotal.amountInPaise)
        assertEquals(RepaymentAllocation.INTEREST_FIRST, p.allocationPolicy)
        assertFalse(p.settlesLoan)
        assertEquals(before, count("repayments") to count("financial_transactions"))
    }

    @Test fun previewMatchesWhatRecordingActuallyStores() {
        val loan = loan(allocation = RepaymentAllocation.PROPORTIONAL)
        val request = NewRepayment(loan.id, Money(rs(2_000)), d("2027-02-01"))
        val preview = run { repos.repayments.previewRepayment(request).getOrThrow() }
        val saved = run { repos.repayments.recordRepayment(request).getOrThrow() }
        assertEquals(preview.toInterest, saved.allocationToInterest)
        assertEquals(preview.toPrincipal, saved.allocationToPrincipal)
        assertEquals(preview.remainingTotal, run { repos.loans.getLoanBalance(loan.id, d("2027-02-01")).getOrThrow() }.totalOutstanding)
    }

    @Test fun previewFlagsAFullSettlementAndRejectsOverpayment() {
        val loan = loan()
        assertTrue(run { repos.repayments.previewRepayment(NewRepayment(loan.id, Money(rs(10_400)), d("2027-02-01"))).getOrThrow() }.settlesLoan)
        assertError(DomainError.RepaymentExceedsBalance::class.java, run { repos.repayments.previewRepayment(NewRepayment(loan.id, Money(rs(10_401)), d("2027-02-01"))) })
        assertError(DomainError.InvalidRepaymentAmount::class.java, run { repos.repayments.previewRepayment(NewRepayment(loan.id, Money(0), d("2027-02-01"))) })
        assertError(DomainError.DateInFuture::class.java, run { repos.repayments.previewRepayment(NewRepayment(loan.id, Money(100), d("2028-01-01"))) })
        assertError(DomainError.DateBeforeLendingDate::class.java, run { repos.repayments.previewRepayment(NewRepayment(loan.id, Money(100), d("2026-12-31"))) })
    }

    @Test fun previewOfACorrectionTreatsTheOldRepaymentAsReversed() {
        val loan = loan()
        val wrong = repay(loan.id, 1_000, "2027-02-01").getOrThrow()
        // Replacing the ₹1,000 with ₹2,000 on the same day: the preview must start from the loan as it was before the wrong entry.
        val p = run { repos.repayments.previewRepayment(NewRepayment(loan.id, Money(rs(2_000)), d("2027-02-01")), replacingRepaymentId = wrong.id).getOrThrow() }
        assertEquals(rs(10_000), p.outstandingPrincipalBefore.amountInPaise)
        assertEquals(rs(8_400), p.remainingPrincipal.amountInPaise)
        assertEquals(1, count("repayments")) // nothing written
    }

    @Test fun aSettledLoanCanStillPreviewTheCorrectionOfItsSettlingRepayment() {
        val loan = loan()
        val settling = run { repos.loans.settleLoan(loan.id, d("2027-02-01")).getOrThrow() }
        val p = run { repos.repayments.previewRepayment(NewRepayment(loan.id, Money(rs(5_000)), d("2027-02-01")), replacingRepaymentId = settling.id).getOrThrow() }
        assertFalse(p.settlesLoan)
        assertEquals(rs(5_400), p.remainingTotal.amountInPaise)
    }

    @Test fun previewOfACorrectionRespectsTheOnlyLatestRule() {
        val loan = loan()
        val r1 = repay(loan.id, 1_000, "2027-02-01").getOrThrow(); repay(loan.id, 1_000, "2027-03-01").getOrThrow()
        assertError(DomainError.ReversalNotAllowed::class.java, run { repos.repayments.previewRepayment(NewRepayment(loan.id, Money(rs(500)), d("2027-03-01")), r1.id) })
    }

    // ================================================== idempotent repayments
    @Test fun aRepaymentWithTheSameClientIdIsRecordedOnce() {
        val loan = loan()
        val req = NewRepayment(loan.id, Money(rs(1_000)), d("2027-02-01"), PaymentMethod.UPI, id = "client-1")
        val first = run { repos.repayments.recordRepayment(req).getOrThrow() }
        val second = run { repos.repayments.recordRepayment(req).getOrThrow() }
        assertEquals("client-1", first.id); assertEquals(first.id, second.id)
        assertEquals(1, count("repayments"))
        assertEquals(rs(9_400), balance(loan.id, "2027-02-01").outstandingPrincipal.amountInPaise) // taken once, not twice
    }

    @Test fun aReplacementWithTheSameClientIdIsAppliedOnce() {
        val loan = loan()
        val wrong = repay(loan.id, 1_000, "2027-02-01").getOrThrow()
        val req = NewRepayment(loan.id, Money(rs(2_000)), d("2027-02-01"), id = "fix-1")
        run { repos.repayments.replaceRepayment(wrong.id, req, "typo").getOrThrow() }
        run { repos.repayments.replaceRepayment(wrong.id, req, "typo").getOrThrow() }
        assertEquals(2, count("repayments"))
        assertEquals(rs(8_400), balance(loan.id, "2027-02-01").outstandingPrincipal.amountInPaise)
    }

    // ================================================== live portfolio
    @Test fun portfolioSumsEveryLoanOfEveryBorrowerFromTheEngine() {
        val a = borrower("Asha"); val c = borrower("Chirag")
        loan(principalRupees = 10_000, lending = "2027-11-30", borrowerId = a.id)             // +₹400 interest by 31 Dec
        loan(principalRupees = 5_000, lending = "2027-11-30", rate = "2", borrowerId = a.id)   // +₹100
        val settled = loan(principalRupees = 3_000, lending = "2027-11-30", rate = "2", borrowerId = c.id)
        run { repos.loans.settleLoan(settled.id, d("2027-12-31")).getOrThrow() }

        val view = run { portfolio.observePortfolio(todayFlow).first() }
        assertEquals(rs(10_400) + rs(5_100), view.summary.totalOutstanding.amountInPaise)
        assertEquals(rs(15_000), view.summary.principalOutstanding.amountInPaise)
        assertEquals(rs(500), view.summary.interestOwed.amountInPaise)
        assertEquals(2, view.summary.openLoans); assertEquals(0, view.summary.overdueLoans); assertEquals(1, view.summary.settledLoans)
        assertEquals(rs(3_060), view.summary.totalRepaymentsReceived.amountInPaise) // settled loan: 3,000 + 60 interest
        val asha = view.borrowers.first { it.borrower.id == a.id }
        assertEquals(2, asha.loans.size); assertEquals(rs(15_500), asha.totalOutstanding.amountInPaise)
        assertEquals(0L, view.borrowers.first { it.borrower.id == c.id }.totalOutstanding.amountInPaise)
    }

    @Test fun overdueLoansAreCounted() {
        loan(principalRupees = 1_000, lending = "2027-01-01", type = LoanType.FIXED_TERM, maturity = "2027-03-01")
        val v = run { portfolio.observePortfolio(todayFlow).first() }
        assertEquals(1, v.summary.overdueLoans); assertEquals(1, v.summary.openLoans)
        assertEquals(LoanStatus.OVERDUE, v.loans.single().status)
    }

    @Test fun anEmptyDatabaseGivesAnEmptyPortfolio() {
        val v = run { portfolio.observePortfolio(todayFlow).first() }
        assertFalse(v.summary.hasAnyLoans); assertEquals(0L, v.summary.totalOutstanding.amountInPaise); assertTrue(v.borrowers.isEmpty())
    }

    @Test fun theDashboardNumbersUpdateByThemselvesWhenARepaymentIsRecorded() = runBlocking {
        val l = loan(principalRupees = 10_000, lending = "2027-11-30")
        val seen = mutableListOf<Long>()
        val job = launch { portfolio.observePortfolio(todayFlow).collect { seen += it.summary.totalOutstanding.amountInPaise } }
        withTimeout(5_000) { while (seen.isEmpty()) delay(20) }
        assertEquals(rs(10_400), seen.last())
        repos.repayments.recordRepayment(NewRepayment(l.id, Money(rs(2_000)), d("2027-12-31"))).getOrThrow()
        withTimeout(5_000) { while (seen.last() != rs(8_400)) delay(20) }
        assertEquals(rs(8_400), seen.last())
        job.cancel()
    }

    @Test fun balancesRevalueWhenTheDateChanges() = runBlocking {
        val l = loan(principalRupees = 10_000, lending = "2027-11-30")
        val date = kotlinx.coroutines.flow.MutableStateFlow(d("2027-12-31"))
        val seen = mutableListOf<Long>()
        val job = launch { portfolio.observePortfolio(date).collect { seen += it.summary.totalOutstanding.amountInPaise } }
        withTimeout(5_000) { while (seen.isEmpty()) delay(20) }
        assertEquals(rs(10_400), seen.last())
        date.value = d("2028-01-30") // a month later, interest has grown
        withTimeout(5_000) { while (seen.last() == rs(10_400)) delay(20) }
        assertEquals(rs(10_800), seen.last())
        assertNotNull(l); job.cancel()
    }

    @Test fun loanDetailIsLiveAndNullForUnknownLoans() {
        val l = loan(lending = "2027-11-30")
        val detail = run { portfolio.observeLoanDetail(l.id, todayFlow).first() }!!
        assertEquals(rs(10_400), detail.balance!!.totalOutstanding.amountInPaise)
        assertEquals(31, detail.daysElapsed)
        assertTrue(detail.canRecordRepayment); assertFalse(detail.hasFinancialHistory)
        assertNull(run { portfolio.observeLoanDetail("ghost", todayFlow).first() })
    }

    @Test fun loanDetailShowsTheRateInForceAfterAChange() {
        val l = loan(lending = "2027-01-01")
        run { repos.loans.changeInterestConfiguration(l.id, config(rate = "6", lending = "2027-06-01")).getOrThrow() }
        assertEquals("4", run { portfolio.observeLoanDetail(l.id, flowOf(d("2027-05-31"))).first() }!!.currentConfiguration.rate.toPlainString())
        val later = run { portfolio.observeLoanDetail(l.id, todayFlow).first() }!!
        assertEquals("6", later.currentConfiguration.rate.toPlainString()); assertEquals(2, later.configurations.size)
    }

    @Test fun settledLoanDetailKnowsWhenItWasSettled() {
        val l = loan(lending = "2027-11-30")
        run { repos.loans.settleLoan(l.id, d("2027-12-15")).getOrThrow() }
        val detail = run { portfolio.observeLoanDetail(l.id, todayFlow).first() }!!
        assertEquals(LoanStatus.SETTLED, detail.status); assertEquals(d("2027-12-15"), detail.settledOn); assertFalse(detail.canRecordRepayment)
    }

    @Test fun recentActivityShowsRealEventsNewestFirstAndHidesInterestBookkeeping() {
        val l = loan(); repay(l.id, 1_000, "2027-02-01").getOrThrow()
        val items = run { portfolio.observeRecentActivity(10).first() }
        assertEquals(listOf(TransactionType.REPAYMENT_RECEIVED, TransactionType.LOAN_CREATED), items.map { it.transaction.type })
        assertEquals("Rahul", items.first().borrowerName)
        assertEquals(1, run { portfolio.observeRecentActivity(1).first() }.size)
    }

    @Test fun archivedBorrowersStayInThePortfolioWithTheirLoans() {
        val l = loan()
        run { repos.borrowers.archiveBorrower(l.borrowerId).getOrThrow() }
        val v = run { portfolio.observePortfolio(todayFlow).first() }
        assertTrue(v.borrowers.single().borrower.isArchived); assertEquals(1, v.borrowers.single().loans.size)
        assertEquals(1, v.summary.openLoans) // money is still owed even though the borrower is archived
    }

    @Test fun identicalBorrowerNamesAreSeparatePeopleWithSeparateTotals() {
        val one = run { repos.borrowers.createBorrower(NewBorrower("Rahul Sharma")).getOrThrow() }
        val two = run { repos.borrowers.createBorrower(NewBorrower("Rahul Sharma")).getOrThrow() }
        loan(principalRupees = 1_000, borrowerId = one.id); loan(principalRupees = 2_000, borrowerId = two.id)
        val v = run { portfolio.observePortfolio(todayFlow).first() }
        assertEquals(2, v.borrowers.size)
        assertEquals(setOf(rs(1_000), rs(2_000)), v.borrowers.map { it.totalLent.amountInPaise }.toSet())
    }
}
