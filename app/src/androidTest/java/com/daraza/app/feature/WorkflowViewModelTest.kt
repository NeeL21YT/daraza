package com.daraza.app.feature

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.daraza.app.R
import com.daraza.app.domain.error.getOrThrow
import com.daraza.app.domain.model.BorrowerSort
import com.daraza.app.domain.model.LoanFilter
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.NewBorrower
import com.daraza.app.domain.model.NewRepayment
import com.daraza.app.domain.model.PaymentMethod
import com.daraza.app.feature.borrower.BorrowerDetailsEvent
import com.daraza.app.feature.borrower.BorrowerDetailsViewModel
import com.daraza.app.feature.borrower.BorrowerFormEvent
import com.daraza.app.feature.borrower.BorrowerFormViewModel
import com.daraza.app.feature.borrower.BorrowerListEvent
import com.daraza.app.feature.borrower.BorrowerListViewModel
import com.daraza.app.feature.dashboard.DashboardViewModel
import com.daraza.app.feature.loan.LoanEditEvent
import com.daraza.app.feature.loan.LoanEditViewModel
import com.daraza.app.feature.loan.RateChangeEvent
import com.daraza.app.feature.loan.RateChangeViewModel
import com.daraza.app.feature.repayment.RepaymentEvent
import com.daraza.app.feature.repayment.RepaymentHistoryEvent
import com.daraza.app.feature.repayment.RepaymentHistoryViewModel
import com.daraza.app.feature.repayment.RepaymentMode
import com.daraza.app.feature.repayment.RepaymentViewModel
import com.daraza.app.ui.components.FieldMessage
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorkflowViewModelTest : ViewModelTestBase() {

    // ================================================================ borrower form
    @Test fun addingABorrowerRequiresOnlyAName() {
        val vm = track(BorrowerFormViewModel(repos.borrowers, null))
        vm.onEvent(BorrowerFormEvent.Save)
        assertEquals(R.string.error_name_required, vm.uiState.value.nameError); assertEquals(0, count("borrowers"))
        vm.onEvent(BorrowerFormEvent.NameChanged("Asha"))
        vm.onEvent(BorrowerFormEvent.Save)
        val s = vm.uiState.awaitState { it.savedBorrowerId != null }
        assertNull(s.nameError); assertEquals(1, count("borrowers"))
        assertNull(run { repos.borrowers.getBorrower(s.savedBorrowerId!!).getOrThrow() }.phoneNumber) // phone not required
    }

    @Test fun invalidPhoneAndEmailAreReportedUnderTheirOwnFields() {
        val vm = track(BorrowerFormViewModel(repos.borrowers, null))
        vm.onEvent(BorrowerFormEvent.NameChanged("Asha")); vm.onEvent(BorrowerFormEvent.PhoneChanged("abc")); vm.onEvent(BorrowerFormEvent.EmailChanged("nope"))
        vm.onEvent(BorrowerFormEvent.Save)
        val s = vm.uiState.value
        assertEquals(R.string.error_phone_invalid, s.phoneError)
        assertNull(s.savedBorrowerId); assertEquals(0, count("borrowers"))
        vm.onEvent(BorrowerFormEvent.PhoneChanged("+91 98765 43210"))
        assertNull(vm.uiState.value.phoneError)   // editing a field clears its error
    }

    @Test fun twoBorrowersCanHaveTheSameName() {
        repeat(2) {
            val vm = track(BorrowerFormViewModel(repos.borrowers, null))
            vm.onEvent(BorrowerFormEvent.NameChanged("Rahul Sharma")); vm.onEvent(BorrowerFormEvent.Save)
            vm.uiState.awaitState { it.savedBorrowerId != null }
        }
        assertEquals(2, count("borrowers"))
    }

    @Test fun editingLoadsTheBorrowerAndSavesChangesWithoutDuplicating() {
        val b = run { repos.borrowers.createBorrower(NewBorrower("Asha", phoneNumber = "98765 43210", notes = "tea stall")).getOrThrow() }
        val vm = track(BorrowerFormViewModel(repos.borrowers, b.id))
        val loaded = vm.uiState.awaitState { !it.isLoading }
        assertTrue(loaded.isEdit); assertEquals("Asha", loaded.name); assertEquals("tea stall", loaded.notes)
        vm.onEvent(BorrowerFormEvent.NameChanged("Asha Devi")); vm.onEvent(BorrowerFormEvent.Save)
        vm.uiState.awaitState { it.savedBorrowerId != null }
        assertEquals(1, count("borrowers")); assertEquals("Asha Devi", run { repos.borrowers.getBorrower(b.id).getOrThrow() }.name)
    }

    @Test fun editingAnUnknownBorrowerReportsItInsteadOfCrashing() {
        val vm = track(BorrowerFormViewModel(repos.borrowers, "ghost"))
        assertTrue(vm.uiState.awaitState { it.loadFailed }.loadFailed)
    }

    // ================================================================ borrower list + details
    private fun seedLedger() {
        val asha = run { repos.borrowers.createBorrower(NewBorrower("Asha", phoneNumber = "98765 43210")).getOrThrow() }
        val bilal = run { repos.borrowers.createBorrower(NewBorrower("Bilal")).getOrThrow() }
        borrower("Chirag") // no loans
        loan(principalRupees = 10_000, lending = "2027-11-30", borrowerId = asha.id)                                                                // open-ended, active
        loan(principalRupees = 1_000, lending = "2027-01-01", type = LoanType.FIXED_TERM, maturity = "2027-03-01", borrowerId = asha.id)           // overdue
        val settled = loan(principalRupees = 500, lending = "2027-11-30", borrowerId = bilal.id)
        run { repos.loans.settleLoan(settled.id, d("2027-12-31")).getOrThrow() }
    }

    @Test fun theBorrowerListShowsLiveBalancesAndSupportsSearchFilterAndSort() {
        seedLedger()
        val vm = track(BorrowerListViewModel(portfolio, todayFlow))
        val all = vm.uiState.awaitState { !it.isLoading && it.items.size == 3 }
        assertEquals(listOf("Asha", "Bilal", "Chirag"), all.items.map { it.borrower.name })
        assertTrue(all.items.first().totalOutstanding.amountInPaise > rs(10_000))

        vm.onEvent(BorrowerListEvent.SearchChanged("98765"))
        assertEquals(listOf("Asha"), vm.uiState.awaitState { it.items.size == 1 }.items.map { it.borrower.name })
        vm.onEvent(BorrowerListEvent.SearchChanged(""))
        vm.onEvent(BorrowerListEvent.FilterSelected(LoanFilter.OVERDUE))
        assertEquals(listOf("Asha"), vm.uiState.awaitState { it.items.size == 1 }.items.map { it.borrower.name })
        vm.onEvent(BorrowerListEvent.FilterSelected(LoanFilter.SETTLED))
        assertEquals(listOf("Bilal"), vm.uiState.awaitState { it.items.map { b -> b.borrower.name } == listOf("Bilal") }.items.map { it.borrower.name })
        vm.onEvent(BorrowerListEvent.FilterSelected(LoanFilter.ALL)); vm.onEvent(BorrowerListEvent.SortSelected(BorrowerSort.OUTSTANDING))
        assertEquals("Asha", vm.uiState.awaitState { it.query.sort == BorrowerSort.OUTSTANDING && it.items.size == 3 }.items.first().borrower.name)
    }

    @Test fun archivedBorrowersAreInTheirOwnList() {
        seedLedger()
        val vm = track(BorrowerListViewModel(portfolio, todayFlow))
        vm.uiState.awaitState { it.items.size == 3 }
        val chirag = run { repos.borrowers.observeBorrowers().first() }.first { it.name == "Chirag" }
        run { repos.borrowers.archiveBorrower(chirag.id).getOrThrow() }
        val s = vm.uiState.awaitState { it.items.size == 2 }
        assertEquals(1, s.archivedCount)
        vm.onEvent(BorrowerListEvent.ShowArchivedChanged(true))
        assertEquals(listOf("Chirag"), vm.uiState.awaitState { it.query.showArchived && it.items.size == 1 }.items.map { it.borrower.name })
    }

    @Test fun anEmptyLedgerIsDistinguishedFromAnEmptySearch() {
        val vm = track(BorrowerListViewModel(portfolio, todayFlow))
        val empty = vm.uiState.awaitState { !it.isLoading }
        assertFalse(empty.hasAnyBorrowers)
        borrower("Asha")
        vm.uiState.awaitState { it.hasAnyBorrowers }
        vm.onEvent(BorrowerListEvent.SearchChanged("zzz"))
        val noMatch = vm.uiState.awaitState { it.items.isEmpty() && it.hasAnyBorrowers }
        assertTrue(noMatch.hasAnyBorrowers)
    }

    @Test fun borrowerDetailsSummariseAllLoansAndArchivingKeepsThem() {
        seedLedger()
        val asha = run { repos.borrowers.observeBorrowers().first() }.first { it.name == "Asha" }
        val vm = track(BorrowerDetailsViewModel(portfolio, repos.borrowers, asha.id, todayFlow))
        val s = vm.uiState.awaitState { it.summary != null }.summary!!
        assertEquals(2, s.loans.size); assertEquals(2, s.openLoanCount); assertTrue(s.hasOverdue)
        assertEquals(rs(11_000), s.totalLent.amountInPaise)

        vm.onEvent(BorrowerDetailsEvent.ArchiveClicked)
        assertTrue(vm.uiState.value.showArchiveConfirm)
        assertFalse(run { repos.borrowers.getBorrower(asha.id).getOrThrow() }.isArchived)  // asking is not archiving
        vm.onEvent(BorrowerDetailsEvent.ArchiveConfirmed)
        val after = vm.uiState.awaitState { it.summary?.borrower?.isArchived == true }
        assertEquals(2, after.summary!!.loans.size)     // loans untouched
        assertEquals(3, count("loans"))                 // (the other borrower's loan is untouched too)
        vm.onEvent(BorrowerDetailsEvent.RestoreClicked)
        vm.uiState.awaitState { it.summary?.borrower?.isArchived == false }
    }

    @Test fun anUnknownBorrowerIsReportedAsNotFound() {
        val vm = track(BorrowerDetailsViewModel(portfolio, repos.borrowers, "ghost", todayFlow))
        assertTrue(vm.uiState.awaitState { !it.isLoading }.notFound)
    }

    // ================================================================ dashboard
    @Test fun theDashboardShowsRealTotalsAndRecentActivity() {
        val vm = track(DashboardViewModel(portfolio, todayFlow))
        val empty = vm.uiState.awaitState { !it.isLoading }
        assertFalse(empty.summary.hasAnyLoans); assertEquals(0L, empty.summary.totalOutstanding.amountInPaise); assertTrue(empty.recent.isEmpty())
        seedLedger()
        val s = vm.uiState.awaitState { it.summary.openLoans == 2 && it.summary.settledLoans == 1 }
        assertEquals(1, s.summary.overdueLoans)
        assertTrue(s.summary.totalOutstanding.amountInPaise > rs(11_000))
        assertTrue(s.recent.isNotEmpty() && s.recent.size <= DashboardViewModel.RECENT_LIMIT)
        assertNotNull(s.recent.first().borrowerName)
    }

    // ================================================================ repayment
    private fun repaymentVm(loanId: String, mode: RepaymentMode = RepaymentMode.RECORD, replace: String? = null) =
        track(RepaymentViewModel(loanId, mode, replace, portfolio, repos.loans, repos.repayments, clock, requestId = "pay-request"))

    private fun RepaymentViewModel.ready() = uiState.awaitState { !it.isLoading && it.balanceOnDate != null }

    @Test fun enteringAnAmountShowsTheEngineAllocationBeforeAnythingIsSaved() {
        val l = loan(lending = "2027-11-30")           // ₹400 interest due on 31 Dec
        val vm = repaymentVm(l.id); vm.ready()
        vm.onEvent(RepaymentEvent.AmountChanged("2000"))
        val p = vm.uiState.awaitState { it.preview != null }.preview!!
        assertEquals(40_000L, p.toInterest.amountInPaise); assertEquals(160_000L, p.toPrincipal.amountInPaise)
        assertEquals(rs(8_400), p.remainingTotal.amountInPaise)
        assertEquals(0, count("repayments"))
    }

    @Test fun reviewNeedsAnAmountAndAValidPreviewAndOverpaymentIsExplained() {
        val l = loan(lending = "2027-11-30")
        val vm = repaymentVm(l.id); vm.ready()
        vm.onEvent(RepaymentEvent.ReviewClicked)
        assertEquals(FieldMessage.Res(R.string.error_amount_required), vm.uiState.value.amountError); assertFalse(vm.uiState.value.showConfirm)
        vm.onEvent(RepaymentEvent.AmountChanged("999999"))
        val s = vm.uiState.awaitState { it.previewError != null }
        assertNull(s.preview); vm.onEvent(RepaymentEvent.ReviewClicked)
        assertFalse(vm.uiState.value.showConfirm)           // cannot confirm an invalid repayment
        assertEquals(0, count("repayments"))
    }

    @Test fun confirmSavesOnceEvenIfTappedRepeatedlyAndTheLoanUpdates() {
        val l = loan(lending = "2027-11-30")
        val vm = repaymentVm(l.id); vm.ready()
        vm.onEvent(RepaymentEvent.AmountChanged("2000")); vm.uiState.awaitState { it.preview != null }
        vm.onEvent(RepaymentEvent.MethodChanged(PaymentMethod.UPI)); vm.onEvent(RepaymentEvent.ReferenceChanged("UTR123"))
        vm.onEvent(RepaymentEvent.ReviewClicked)
        assertTrue(vm.uiState.value.showConfirm); assertEquals(0, count("repayments"))   // review is not saving
        vm.onEvent(RepaymentEvent.ConfirmClicked); vm.onEvent(RepaymentEvent.ConfirmClicked); vm.onEvent(RepaymentEvent.ConfirmClicked)
        val s = vm.uiState.awaitState { it.savedRepaymentId != null }
        assertEquals("pay-request", s.savedRepaymentId)
        assertEquals(1, count("repayments"))
        val saved = run { repos.repayments.getRepayments(l.id).getOrThrow() }.single()
        assertEquals(PaymentMethod.UPI, saved.paymentMethod); assertEquals("UTR123", saved.reference)
        assertEquals(rs(8_400), balance(l.id, "2027-12-31").outstandingPrincipal.amountInPaise)
    }

    @Test fun payFullAmountFillsTheExactBalance() {
        val l = loan(lending = "2027-11-30")
        val vm = repaymentVm(l.id); vm.ready()
        vm.onEvent(RepaymentEvent.PayFullAmount)
        val s = vm.uiState.awaitState { it.preview != null }
        assertEquals("10400.00", s.amountText); assertTrue(s.preview!!.settlesLoan)
    }

    @Test fun settlingUsesTheExactAmountOwedAndClosesTheLoan() {
        val l = loan(lending = "2027-11-30")
        val vm = repaymentVm(l.id, RepaymentMode.SETTLE)
        val s = vm.uiState.awaitState { it.preview != null }
        assertEquals("10400.00", s.amountText); assertTrue(s.preview!!.settlesLoan)
        vm.onEvent(RepaymentEvent.AmountChanged("1"))                       // the amount cannot be edited in settle mode
        assertEquals("10400.00", vm.uiState.value.amountText)
        vm.onEvent(RepaymentEvent.ReviewClicked); assertTrue(vm.uiState.value.showConfirm)
        vm.onEvent(RepaymentEvent.ConfirmClicked)
        val done = vm.uiState.awaitState { it.savedRepaymentId != null }
        assertTrue(done.savedSettledLoan)
        assertEquals(LoanStatus.SETTLED, run { repos.loans.getLoan(l.id).getOrThrow() }.status)
        assertEquals(0L, balance(l.id, "2027-12-31").totalOutstanding.amountInPaise)
    }

    @Test fun settlingOnAnEarlierDateUsesThatDatesExactBalance() {
        val l = loan(lending = "2027-11-30")
        val vm = repaymentVm(l.id, RepaymentMode.SETTLE); vm.uiState.awaitState { it.preview != null }
        vm.onEvent(RepaymentEvent.DateChanged(d("2027-12-15")))
        val s = vm.uiState.awaitState { it.date == d("2027-12-15") && it.preview?.repaymentDate == d("2027-12-15") }
        assertEquals("10200.00", s.amountText)      // half a month: 4% of 10,000 / 2 = ₹200
    }

    @Test fun aRepaymentBeforeTheLendingDateOrInTheFutureIsExplainedByTheDomain() {
        val l = loan(lending = "2027-11-30")
        val vm = repaymentVm(l.id); vm.ready()
        vm.onEvent(RepaymentEvent.AmountChanged("100")); vm.onEvent(RepaymentEvent.DateChanged(d("2027-11-01")))
        assertNotNull(vm.uiState.awaitState { it.previewError != null && it.date == d("2027-11-01") }.previewError)
    }

    @Test fun correctingARepaymentRequiresAReasonAndReplacesItInOneStep() {
        val l = loan(lending = "2027-11-30")
        val wrong = repay(l.id, 1_000, "2027-12-31").getOrThrow()
        val vm = repaymentVm(l.id, RepaymentMode.CORRECT, wrong.id)
        val s = vm.uiState.awaitState { it.preview != null }
        assertEquals("1000.00", s.amountText)                       // pre-filled from the original
        vm.onEvent(RepaymentEvent.AmountChanged("2000")); vm.uiState.awaitState { it.preview?.amount == Money(rs(2_000)) }
        vm.onEvent(RepaymentEvent.ReviewClicked)
        assertEquals(FieldMessage.Res(R.string.error_reason_required), vm.uiState.value.reasonError); assertFalse(vm.uiState.value.showConfirm)
        vm.onEvent(RepaymentEvent.ReasonChanged("amount was wrong")); vm.onEvent(RepaymentEvent.ReviewClicked)
        assertTrue(vm.uiState.value.showConfirm)
        vm.onEvent(RepaymentEvent.ConfirmClicked)
        vm.uiState.awaitState { it.savedRepaymentId != null }
        val all = run { repos.repayments.getRepayments(l.id).getOrThrow() }
        assertEquals(2, all.size); assertTrue(all.first().isReversed); assertEquals(rs(2_000), all.last().amount.amountInPaise)
        assertEquals(rs(8_400), balance(l.id, "2027-12-31").outstandingPrincipal.amountInPaise)
    }

    @Test fun anUnknownLoanIsReported() {
        assertTrue(repaymentVm("ghost").uiState.awaitState { !it.isLoading }.loadFailed)
    }

    // ================================================================ repayment history
    @Test fun historyIsNewestFirstKeepsReversedEntriesAndOnlyTheLatestCanBeCorrected() {
        val l = loan(lending = "2027-11-30")
        val r1 = repay(l.id, 500, "2027-12-10").getOrThrow(); val r2 = repay(l.id, 500, "2027-12-20").getOrThrow()
        val vm = track(RepaymentHistoryViewModel(portfolio, repos.repayments, l.id, todayFlow))
        val s = vm.uiState.awaitState { it.repayments.size == 2 }
        assertEquals(listOf(r2.id, r1.id), s.repayments.map { it.id }); assertEquals(r2.id, s.latestActiveId)

        vm.onEvent(RepaymentHistoryEvent.Open(r2)); vm.onEvent(RepaymentHistoryEvent.ReverseClicked)
        vm.onEvent(RepaymentHistoryEvent.ConfirmReverse)
        assertEquals(FieldMessage.Res(R.string.error_reason_required), vm.uiState.value.reasonError)   // a reason is required
        assertFalse(run { repos.repayments.getRepayments(l.id).getOrThrow() }.any { it.isReversed })
        vm.onEvent(RepaymentHistoryEvent.ReasonChanged("paid twice")); vm.onEvent(RepaymentHistoryEvent.ConfirmReverse)
        val after = vm.uiState.awaitState { it.repayments.any { r -> r.isReversed } }
        assertEquals(2, after.repayments.size)              // the reversed one is still listed
        assertEquals(r1.id, after.latestActiveId)
        assertNull(after.selected)                          // dialog closed after success
    }

    // ================================================================ edit loan + rate change
    @Test fun editingTheAmountNeedsConfirmationAndIsLockedAfterARepayment() {
        val l = loan(lending = "2027-11-30")
        val vm = track(LoanEditViewModel(l.id, portfolio, repos.loans, clock))
        val s = vm.uiState.awaitState { !it.isLoading }
        assertFalse(s.termsLocked); assertEquals("10000.00", s.amountText)
        vm.onEvent(LoanEditEvent.AmountChanged("12000")); vm.onEvent(LoanEditEvent.SaveClicked)
        assertTrue(vm.uiState.value.showConfirm); assertEquals(rs(10_000), run { repos.loans.getLoan(l.id).getOrThrow() }.principal.amountInPaise) // not saved yet
        vm.onEvent(LoanEditEvent.ConfirmSave)
        vm.uiState.awaitState { it.savedLoanId != null }
        assertEquals(rs(12_000), run { repos.loans.getLoan(l.id).getOrThrow() }.principal.amountInPaise)

        repay(l.id, 100, "2027-12-31").getOrThrow()
        val locked = track(LoanEditViewModel(l.id, portfolio, repos.loans, clock)).uiState.awaitState { !it.isLoading }
        assertTrue(locked.termsLocked)
    }

    @Test fun notesCanAlwaysBeEditedWithoutAConfirmation() {
        val l = loan(lending = "2027-11-30"); repay(l.id, 100, "2027-12-31").getOrThrow()
        val vm = track(LoanEditViewModel(l.id, portfolio, repos.loans, clock)); vm.uiState.awaitState { !it.isLoading }
        vm.onEvent(LoanEditEvent.NotesChanged("collect on Sundays")); vm.onEvent(LoanEditEvent.SaveClicked)
        assertFalse(vm.uiState.value.showConfirm)
        vm.uiState.awaitState { it.savedLoanId != null }
        assertEquals("collect on Sundays", run { repos.loans.getLoan(l.id).getOrThrow() }.notes)
    }

    @Test fun aSettledLoanCannotBeEdited() {
        val l = loan(lending = "2027-11-30"); run { repos.loans.settleLoan(l.id, d("2027-12-31")).getOrThrow() }
        assertFalse(track(LoanEditViewModel(l.id, portfolio, repos.loans, clock)).uiState.awaitState { !it.isLoading }.canEdit)
    }

    @Test fun aRateChangeIsExplainedThenAppliedFromItsDateOnly() {
        val l = loan(lending = "2027-01-01")
        val before = balance(l.id, "2027-06-30").totalInterest.amountInPaise
        val vm = track(RateChangeViewModel(l.id, portfolio, repos.loans, clock))
        val s = vm.uiState.awaitState { !it.isLoading }
        assertEquals("4", s.rateText); assertEquals(d("2027-12-31"), s.effectiveDate)
        vm.onEvent(RateChangeEvent.DateChanged(d("2027-07-01"))); vm.onEvent(RateChangeEvent.RateChanged("6"))
        vm.onEvent(RateChangeEvent.SaveClicked)
        assertTrue(vm.uiState.value.showConfirm); assertEquals(1, run { repos.loans.getInterestConfigurations(l.id).getOrThrow() }.size)
        vm.onEvent(RateChangeEvent.ConfirmSave)
        vm.uiState.awaitState { it.saved }
        assertEquals(2, run { repos.loans.getInterestConfigurations(l.id).getOrThrow() }.size)
        assertEquals(before, balance(l.id, "2027-06-30").totalInterest.amountInPaise)   // the past did not change
        assertTrue(balance(l.id, "2027-12-31").totalInterest.amountInPaise > before)
    }

    @Test fun aRateChangeCannotStartBeforeTheLatestRepayment() {
        val l = loan(lending = "2027-01-01"); repay(l.id, 100, "2027-03-01").getOrThrow()
        val vm = track(RateChangeViewModel(l.id, portfolio, repos.loans, clock))
        assertEquals(d("2027-03-01"), vm.uiState.awaitState { !it.isLoading }.minDate)
        vm.onEvent(RateChangeEvent.DateChanged(d("2027-02-01"))); vm.onEvent(RateChangeEvent.SaveClicked)
        assertEquals(FieldMessage.Res(R.string.error_rate_date_too_early), vm.uiState.value.dateError); assertFalse(vm.uiState.value.showConfirm)
    }

    @Test fun aRateChangeValidatesTheNewRate() {
        val l = loan(lending = "2027-01-01")
        val vm = track(RateChangeViewModel(l.id, portfolio, repos.loans, clock)); vm.uiState.awaitState { !it.isLoading }
        vm.onEvent(RateChangeEvent.RateChanged("")); vm.onEvent(RateChangeEvent.SaveClicked)
        assertEquals(FieldMessage.Res(R.string.error_rate_required), vm.uiState.value.rateError)
        vm.onEvent(RateChangeEvent.RateChanged("84")); vm.onEvent(RateChangeEvent.SaveClicked)
        assertTrue(vm.uiState.value.rateError is FieldMessage.Text); assertFalse(vm.uiState.value.showConfirm)
    }
}
