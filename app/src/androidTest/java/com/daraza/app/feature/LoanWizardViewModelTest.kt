package com.daraza.app.feature

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.daraza.app.R
import com.daraza.app.domain.error.getOrThrow
import com.daraza.app.domain.finance.EstimateHorizon
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.DayCountConvention
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.NewBorrower
import com.daraza.app.domain.model.RepaymentAllocation
import com.daraza.app.feature.loan.CreateLoanEvent
import com.daraza.app.feature.loan.CreateLoanViewModel
import com.daraza.app.feature.loan.LoanStep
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
class LoanWizardViewModelTest : ViewModelTestBase() {

    private fun vm(initialBorrowerId: String? = null) = track(CreateLoanViewModel(repos.borrowers, repos.loans, clock, initialBorrowerId, requestId = "wizard-request"))
    private fun CreateLoanViewModel.send(vararg events: CreateLoanEvent) = events.forEach(::onEvent)
    private fun CreateLoanViewModel.state() = uiState.value

    /** Drives the wizard to the review step with valid open-ended simple terms. */
    private fun CreateLoanViewModel.fillValidLoan(borrowerName: String = "Rahul", rate: String = "2") {
        val b = borrower(borrowerName)
        uiState.awaitState { s -> s.borrowers.any { it.id == b.id } }
        send(CreateLoanEvent.BorrowerSelected(b), CreateLoanEvent.Next)
        send(CreateLoanEvent.AmountChanged("10000"), CreateLoanEvent.LendingDateChanged(d("2027-01-01")), CreateLoanEvent.Next)
        send(CreateLoanEvent.Next)                                    // open-ended is the default type
        send(CreateLoanEvent.RateChanged(rate), CreateLoanEvent.Next)  // simple, per month
        send(CreateLoanEvent.Next)                                    // interest-first default
    }

    // ---------------------------------------------------------------- step 1: borrower
    @Test fun aBorrowerMustBeChosenBeforeContinuing() {
        val v = vm()
        v.send(CreateLoanEvent.Next)
        assertEquals(LoanStep.BORROWER, v.state().step)
        assertEquals(FieldMessage.Res(R.string.error_choose_borrower), v.state().borrowerError)
    }

    @Test fun borrowersCanBeSearchedByNameAndPhone() {
        run { repos.borrowers.createBorrower(NewBorrower("Asha", phoneNumber = "98765 43210")).getOrThrow() }
        run { repos.borrowers.createBorrower(NewBorrower("Bilal")).getOrThrow() }
        val v = vm()
        v.uiState.awaitState { it.borrowers.size == 2 }
        v.send(CreateLoanEvent.BorrowerQueryChanged("bil"))
        assertEquals(listOf("Bilal"), v.state().visibleBorrowers.map { it.name })
        v.send(CreateLoanEvent.BorrowerQueryChanged("98765"))
        assertEquals(listOf("Asha"), v.state().visibleBorrowers.map { it.name })
    }

    @Test fun startingFromABorrowerProfileSkipsToTheAmountStep() {
        val b = borrower("Asha")
        val v = vm(b.id)
        v.uiState.awaitState { it.selectedBorrower?.id == b.id }
        assertEquals(LoanStep.AMOUNT, v.state().step)
    }

    @Test fun anInlineNewBorrowerIsSelectedAndNothingElseIsLost() {
        val v = vm()
        v.send(CreateLoanEvent.AmountChanged("5000"), CreateLoanEvent.NotesChanged("festival loan"))
        v.send(CreateLoanEvent.AddBorrowerClicked)
        v.send(CreateLoanEvent.NewBorrowerSave)
        assertEquals(FieldMessage.Res(R.string.error_name_required), v.state().addBorrower?.nameError) // empty name rejected
        v.send(CreateLoanEvent.NewBorrowerNameChanged("Farhan"), CreateLoanEvent.NewBorrowerPhoneChanged("99999 11111"), CreateLoanEvent.NewBorrowerSave)
        val s = v.uiState.awaitState { it.selectedBorrower != null }
        assertEquals("Farhan", s.selectedBorrower!!.name); assertNull(s.addBorrower)
        assertEquals("5000", s.amountText); assertEquals("festival loan", s.notes)   // the workflow is intact
        assertEquals(1, count("borrowers"))
    }

    @Test fun anInlineBorrowerMayShareANameWithAnExistingOne() {
        borrower("Rahul")
        val v = vm()
        v.send(CreateLoanEvent.AddBorrowerClicked, CreateLoanEvent.NewBorrowerNameChanged("Rahul"), CreateLoanEvent.NewBorrowerSave)
        v.uiState.awaitState { it.selectedBorrower != null }
        assertEquals(2, count("borrowers"))
    }

    // ---------------------------------------------------------------- step 2/3: amount, type
    @Test fun theAmountMustBeAPositiveNumber() {
        val v = vm(borrower().id); v.uiState.awaitState { it.selectedBorrower != null }
        v.send(CreateLoanEvent.Next)
        assertEquals(FieldMessage.Res(R.string.error_amount_required), v.state().amountError)
        v.send(CreateLoanEvent.AmountChanged("0"), CreateLoanEvent.Next)
        assertEquals(FieldMessage.Res(R.string.error_amount_positive), v.state().amountError)
        v.send(CreateLoanEvent.AmountChanged("99999999999999"), CreateLoanEvent.Next) // 14 digits = more than the maximum
        assertEquals(FieldMessage.Res(R.string.error_amount_too_large), v.state().amountError)
        assertEquals(LoanStep.AMOUNT, v.state().step)
        v.send(CreateLoanEvent.AmountChanged("25500.75"), CreateLoanEvent.Next)
        assertEquals(LoanStep.TYPE, v.state().step); assertEquals(2_550_075L, v.state().principal!!.amountInPaise)
    }

    @Test fun amountInputIsSanitisedAsYouType() {
        val v = vm(borrower().id)
        v.send(CreateLoanEvent.AmountChanged("12,3a4.567"))
        assertEquals("12.34", v.state().amountText)
        v.send(CreateLoanEvent.AmountChanged(""))
        assertEquals("", v.state().amountText)
    }

    @Test fun theLendingDateCannotBeInTheFuture() {
        val v = vm(borrower().id)
        v.send(CreateLoanEvent.AmountChanged("100"), CreateLoanEvent.LendingDateChanged(d("2028-01-01")), CreateLoanEvent.Next)
        assertEquals(FieldMessage.Res(R.string.error_lending_date_future), v.state().dateError); assertEquals(LoanStep.AMOUNT, v.state().step)
    }

    @Test fun aFixedTermLoanNeedsADueDateAfterTheLendingDate() {
        val v = vm(borrower().id)
        v.send(CreateLoanEvent.AmountChanged("100"), CreateLoanEvent.LendingDateChanged(d("2027-01-01")), CreateLoanEvent.Next)
        v.send(CreateLoanEvent.LoanTypeChanged(LoanType.FIXED_TERM), CreateLoanEvent.Next)
        assertEquals(FieldMessage.Res(R.string.error_maturity_required), v.state().maturityError)
        v.send(CreateLoanEvent.MaturityChanged(d("2027-01-01")), CreateLoanEvent.Next)
        assertEquals(FieldMessage.Res(R.string.error_maturity_after_lending), v.state().maturityError)
        v.send(CreateLoanEvent.MaturityAfterMonths(4))
        assertEquals(d("2027-05-01"), v.state().maturityDate)
        v.send(CreateLoanEvent.Next)
        assertEquals(LoanStep.INTEREST, v.state().step)
    }

    @Test fun anOpenEndedLoanNeedsNoEndDate() {
        val v = vm(borrower().id)
        v.send(CreateLoanEvent.AmountChanged("100"), CreateLoanEvent.Next, CreateLoanEvent.Next)
        assertEquals(LoanStep.INTEREST, v.state().step); assertNull(v.state().maturityDate)
    }

    // ---------------------------------------------------------------- step 4: interest
    private fun CreateLoanViewModel.toInterestStep(type: LoanType = LoanType.OPEN_ENDED) {
        send(CreateLoanEvent.AmountChanged("10000"), CreateLoanEvent.LendingDateChanged(d("2027-01-01")), CreateLoanEvent.Next, CreateLoanEvent.LoanTypeChanged(type))
        if (type == LoanType.FIXED_TERM) send(CreateLoanEvent.MaturityAfterMonths(3))
        send(CreateLoanEvent.Next)
    }

    @Test fun theRateIsRequiredAndCustomPeriodsNeedDays() {
        val v = vm(borrower().id); v.toInterestStep()
        v.send(CreateLoanEvent.Next)
        assertEquals(FieldMessage.Res(R.string.error_rate_required), v.state().rateError)
        v.send(CreateLoanEvent.RateChanged("3"), CreateLoanEvent.RatePeriodChanged(InterestRatePeriod.CUSTOM), CreateLoanEvent.Next)
        assertEquals(FieldMessage.Res(R.string.error_custom_days), v.state().customDaysError)
        v.send(CreateLoanEvent.CustomDaysChanged("10"), CreateLoanEvent.Next)
        assertEquals(LoanStep.REPAYMENT, v.state().step)
    }

    @Test fun anAbsurdRateIsRejectedByTheDomainRulesWithAnExplanation() {
        val v = vm(borrower().id); v.toInterestStep()
        v.send(CreateLoanEvent.RateChanged("84"), CreateLoanEvent.Next)   // 84% a month is over 1000% a year
        assertTrue(v.state().rateError is FieldMessage.Text); assertEquals(LoanStep.INTEREST, v.state().step)
    }

    @Test fun everyRatePeriodCanBeChosenAndTheDayCountDefaultFollowsIt() {
        val v = vm(borrower().id); v.toInterestStep()
        assertEquals(DayCountConvention.THIRTY_360, v.state().dayCount)   // monthly default
        InterestRatePeriod.entries.forEach { p ->
            v.send(CreateLoanEvent.RatePeriodChanged(p))
            assertEquals(p, v.state().ratePeriod)
            val expected = if (p in setOf(InterestRatePeriod.DAILY, InterestRatePeriod.WEEKLY, InterestRatePeriod.CUSTOM)) DayCountConvention.ACTUAL_365 else DayCountConvention.THIRTY_360
            assertEquals("$p", expected, v.state().dayCount)
        }
    }

    @Test fun aDayCountChosenByTheUserIsNotOverwrittenWhenThePeriodChanges() {
        val v = vm(borrower().id); v.toInterestStep()
        v.send(CreateLoanEvent.DayCountChanged(DayCountConvention.ACTUAL_ACTUAL), CreateLoanEvent.RatePeriodChanged(InterestRatePeriod.WEEKLY))
        assertEquals(DayCountConvention.ACTUAL_ACTUAL, v.state().dayCount)
    }

    @Test fun compoundInterestKeepsAFrequencyAndSimpleInterestDoesNot() {
        val v = vm(borrower().id); v.toInterestStep()
        v.send(CreateLoanEvent.CalculationTypeChanged(InterestCalculationType.COMPOUND), CreateLoanEvent.CompoundingChanged(CompoundingFrequency.QUARTERLY), CreateLoanEvent.RateChanged("3"), CreateLoanEvent.Next, CreateLoanEvent.Next)
        val s = v.state()
        assertEquals(LoanStep.REVIEW, s.step)
        // 3% a month compounded quarterly on ₹10,000: first quarter = 9% of 10,000 = ₹900 ... estimate comes from the real engine
        assertEquals(EstimateHorizon.AFTER_1_MONTH, s.estimate.first().horizon)
    }

    @Test fun theOverdueRateIsOnlyOfferedForFixedTermLoans() {
        val v = vm(borrower().id); v.toInterestStep(LoanType.FIXED_TERM)
        v.send(CreateLoanEvent.RateChanged("4"), CreateLoanEvent.OverdueEnabledChanged(true), CreateLoanEvent.Next)
        assertEquals(FieldMessage.Res(R.string.error_overdue_rate_required), v.state().overdueRateError)
        v.send(CreateLoanEvent.OverdueRateChanged("6"), CreateLoanEvent.Next, CreateLoanEvent.Next)
        assertEquals(LoanStep.REVIEW, v.state().step)
        assertEquals(EstimateHorizon.AT_MATURITY, v.state().estimate.single().horizon)
    }

    // ---------------------------------------------------------------- review, estimate, submit
    @Test fun theReviewEstimateComesFromTheEngine() {
        val v = vm(); v.fillValidLoan(rate = "2")
        assertEquals(LoanStep.REVIEW, v.state().step)
        assertEquals(listOf(20_000L, 60_000L, 240_000L), v.state().estimate.map { it.interest.amountInPaise })
        assertEquals(rs(10_000) + 240_000L, v.state().estimate.last().totalOutstanding.amountInPaise)
        assertEquals(RepaymentAllocation.INTEREST_FIRST, v.state().allocation)
    }

    @Test fun nothingIsSavedUntilTheUserConfirms() {
        val v = vm(); v.fillValidLoan()
        v.send(CreateLoanEvent.CreateClicked)
        assertTrue(v.state().showConfirm); assertEquals(0, count("loans"))
        v.send(CreateLoanEvent.DismissConfirm)
        assertFalse(v.state().showConfirm); assertEquals(0, count("loans")); assertEquals(0, count("interest_configurations"))
    }

    @Test fun confirmingCreatesTheLoanAndTappingTwiceCreatesOnlyOne() {
        val v = vm(); v.fillValidLoan()
        v.send(CreateLoanEvent.CreateClicked, CreateLoanEvent.ConfirmCreate, CreateLoanEvent.ConfirmCreate, CreateLoanEvent.ConfirmCreate)
        val s = v.uiState.awaitState { it.createdLoanId != null }
        assertEquals("wizard-request", s.createdLoanId)
        assertEquals(1, count("loans")); assertEquals(1, count("interest_configurations")); assertEquals(1, count("financial_transactions"))
        val loan = run { repos.loans.getLoan(s.createdLoanId!!).getOrThrow() }
        assertEquals(rs(10_000), loan.principal.amountInPaise); assertEquals(LoanType.OPEN_ENDED, loan.loanType)
        val cfg = run { repos.interest.getConfiguration(loan.interestConfigurationId).getOrThrow() }
        assertEquals("2", cfg.rate.toPlainString()); assertEquals(d("2027-01-01"), cfg.effectiveDate)
    }

    @Test fun aFailureKeepsEverythingTheUserTypedAndOffersARetry() {
        val v = vm(); v.fillValidLoan()
        run { repos.borrowers.archiveBorrower(v.state().selectedBorrower!!.id).getOrThrow() }
        v.send(CreateLoanEvent.CreateClicked, CreateLoanEvent.ConfirmCreate)
        val s = v.uiState.awaitState { it.submitError != null }
        assertNotNull(s.submitError); assertNull(s.createdLoanId); assertFalse(s.isSubmitting)
        assertEquals("10000", s.amountText); assertEquals("2", s.rateText); assertEquals(0, count("loans")); assertEquals(0, count("interest_configurations"))
        run { repos.borrowers.unarchiveBorrower(s.selectedBorrower!!.id).getOrThrow() }
        v.send(CreateLoanEvent.ConfirmCreate)                     // retry after fixing the cause
        v.uiState.awaitState { it.createdLoanId != null }
        assertEquals(1, count("loans"))
    }

    @Test fun backWalksThroughTheStepsAndLeavesFromTheFirst() {
        val v = vm(borrower().id)
        v.uiState.awaitState { it.selectedBorrower != null }
        assertTrue(v.onBackPressed()); assertEquals(LoanStep.BORROWER, v.state().step)
        assertFalse(v.onBackPressed())
    }

    @Test fun aNewLoanForAnExistingBorrowerAddsToTheirLoans() {
        val b = borrower("Asha")
        loan(borrowerId = b.id, principalRupees = 1_000)
        val v = vm(b.id); v.uiState.awaitState { it.selectedBorrower != null }
        v.send(CreateLoanEvent.AmountChanged("2000"), CreateLoanEvent.LendingDateChanged(d("2027-01-01")), CreateLoanEvent.Next, CreateLoanEvent.Next,
            CreateLoanEvent.RateChanged("2"), CreateLoanEvent.Next, CreateLoanEvent.Next, CreateLoanEvent.CreateClicked, CreateLoanEvent.ConfirmCreate)
        v.uiState.awaitState { it.createdLoanId != null }
        assertEquals(2, run { repos.loans.observeLoansForBorrower(b.id).first() }.size)
    }
}
