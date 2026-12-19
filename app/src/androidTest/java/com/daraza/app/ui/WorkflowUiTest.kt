package com.daraza.app.ui

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.daraza.app.domain.error.getOrThrow
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanType
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The Stage 3 workflows driven through the real UI. */
@RunWith(AndroidJUnit4::class)
class WorkflowUiTest : UiTestBase() {

    // ======================================================= navigation + empty states
    @Test fun theDashboardStartsEmptyAndHonest() {
        launchApp()
        assertShown("₹0.00")
        assertShown("No lending records yet")
        assertShown("No activity yet")
        listOf("Add borrower", "Create loan", "Record repayment", "View ledger").forEach { assertShown(it, substring = false) }
    }

    @Test fun theFourTabsWork() {
        launchApp()
        openTab("Ledger"); assertShown("My Ledger"); assertShown("Your lending records will appear here.")
        openTab("Assistant"); assertShown("Daraza AI")
        openTab("Settings"); assertShown("Appearance")
        openTab("Home"); assertShown("Overview")
    }

    @Test fun quickActionsOpenTheRightScreensAndReturn() {
        launchApp()
        tap("Add borrower"); assertShown("Full name"); back(); assertShown("Overview")
        tap("Create loan"); assertShown("Who are you lending to?"); back(); assertShown("Overview")
        tap("Record repayment"); assertShown("No open loans"); back(); assertShown("Overview")
        tap("View ledger"); assertShown("My Ledger")
    }

    @Test fun theTabBarIsHiddenOnDetailScreens() {
        launchApp()
        tap("Add borrower")
        assertShown("Full name")
        assertNotShown("Settings", substring = false)
    }

    // ======================================================= borrowers
    @Test fun aBorrowerCanBeAddedWithJustAName() {
        launchApp(); openTab("Ledger"); tap("Add your first borrower")
        tap("Save"); assertShown("Enter the borrower's name.")
        assertEquals(0, count("borrowers"))
        typeInto("Full name", "Asha Devi"); tap("Save")
        assertShown("Borrower added")            // confirmation
        assertShown("Asha Devi"); assertShown("No loans yet")
        assertEquals(1, count("borrowers"))
    }

    @Test fun duplicateNamesAreAllowedAndListedSeparately() {
        addBorrower("Rahul Sharma", "98765 43210"); addBorrower("Rahul Sharma")
        launchApp(); openTab("Ledger")
        waitForText("Rahul Sharma")
        assertEquals(2, texts("Rahul Sharma", substring = false).fetchSemanticsNodes().size)
    }

    @Test fun invalidPhoneAndEmailShowClearMessages() {
        launchApp(); tap("Add borrower")
        typeInto("Full name", "Asha"); typeInto("Phone number", "abc"); tap("Save")
        assertShown("That phone number does not look right.")
        assertEquals(0, count("borrowers"))
    }

    @Test fun aBorrowerProfileShowsTotalsAndLoanHistory() {
        val asha = addBorrower("Asha", "98765 43210")
        val l1 = addLoan(asha, 10_000); addLoan(asha, 5_000, rate = "2"); addRepayment(l1, 1_000, "2027-12-31")
        launchApp(); openTab("Ledger"); tap("Asha")
        assertShown("98765 43210"); assertShown("Total lent"); assertShown("₹15,000.00")
        assertShown("2 loans"); assertShown("Loans")
        // ₹10,400 - ₹1,000 + ₹5,100 = ₹14,500 outstanding
        assertShown("₹14,500.00")
        assertShown("Add loan")
    }

    @Test fun archivingNeedsConfirmationAndKeepsEveryLoan() {
        val asha = addBorrower("Asha"); addLoan(asha)
        launchApp(); openTab("Ledger"); tap("Asha")
        tap("Archive"); assertShown("Archive this borrower?")
        tap("Cancel"); assertShown("Active")
        assertFalse(sync { container.borrowerRepository.getBorrower(asha.id).getOrThrow() }.isArchived)
        tap("Archive"); tapLast("Archive")
        waitForText("Restore"); assertShown("Archived")
        assertTrue(sync { container.borrowerRepository.getBorrower(asha.id).getOrThrow() }.isArchived)
        assertEquals(1, count("loans")); assertShown("Loan of 30 Nov 2027")
    }

    @Test fun editingABorrowerSavesTheChanges() {
        val asha = addBorrower("Asha")
        launchApp(); openTab("Ledger"); tap("Asha"); tap("Edit")
        waitForText("Edit borrower"); typeInto("Notes", "tea stall"); tap("Save")
        waitForText("Borrower updated")
        assertEquals("tea stall", sync { container.borrowerRepository.getBorrower(asha.id).getOrThrow() }.notes)
        assertEquals(1, count("borrowers"))
    }

    // ======================================================= ledger search and filters
    @Test fun theLedgerSearchesByNameAndPhoneAndFilters() {
        val asha = addBorrower("Asha", "98765 43210"); val bilal = addBorrower("Bilal"); addBorrower("Chirag")
        addLoan(asha, 1_000, lending = "2027-01-01", type = LoanType.FIXED_TERM, maturity = "2027-03-01")      // overdue
        val settled = addLoan(bilal, 500); sync { container.loanRepository.settleLoan(settled.id, d("2027-12-31")).getOrThrow() }
        launchApp(); openTab("Ledger")
        waitForText("Chirag"); assertShown("Asha"); assertShown("Bilal")

        searchFor("bil"); waitForNoText("Asha"); assertShown("Bilal")
        rule.onNode(hasContentDescription("Clear search")).performClick(); waitForText("Asha")
        searchFor("98765"); waitForNoText("Bilal"); assertShown("Asha")
        rule.onNode(hasContentDescription("Clear search")).performClick(); waitForText("Bilal")

        tap("Overdue", 0); waitForNoText("Bilal"); assertShown("Asha"); assertNotShown("Chirag")
        tap("Settled", 0); waitForNoText("Asha"); assertShown("Bilal")
        tap("All", 0); waitForText("Chirag")
    }

    @Test fun theLedgerShowsOutstandingAndActiveLoanCounts() {
        val asha = addBorrower("Asha"); addLoan(asha, 10_000); addLoan(asha, 5_000, rate = "2")
        launchApp(); openTab("Ledger")
        assertShown("2 active loans"); assertShown("₹15,500.00"); assertShown("Active")
    }

    // ======================================================= the loan wizard
    @Test fun theWizardCreatesAnOpenEndedLoanStepByStepWithExplicitConfirmation() {
        addBorrower("Asha")
        launchApp(); openTab("Ledger"); tapAddLoanFab()
        assertShown("Step 1 of 6"); tap("Next"); assertShown("Choose a borrower to continue.")   // validation, no progress
        tap("Asha"); tap("Next")

        assertShown("Step 2 of 6"); typeInto("Amount lent", "10000"); assertShown("₹10,000.00"); tap("Next")
        assertShown("Step 3 of 6"); assertShown("Open-ended loan"); assertShown("Fixed-term loan"); tap("Next")
        assertShown("Step 4 of 6"); tap("Next"); assertShown("Enter the interest rate.")
        typeInto("Interest rate (%)", "2"); tap("Next")
        assertShown("Step 5 of 6"); assertShown("Interest first"); tap("Next")

        assertShown("Step 6 of 6"); assertShown("Review")
        assertShown("2% per month"); assertShown("Open-ended — no maturity date."); assertShown("Simple interest")
        assertShown("An estimate only")          // clearly labelled
        assertShown("₹10,000.00")

        tap("Review and create"); assertShown("Create this loan?")
        assertEquals("nothing is saved until the user confirms", 0, count("loans"))
        tap("Cancel"); assertEquals(0, count("loans"))
        tap("Review and create"); tapLast("Create loan")

        waitForText("Loan details"); assertShown("Total outstanding"); assertShown("Loan created")
        assertEquals(1, count("loans")); assertEquals(1, count("interest_configurations")); assertEquals(1, count("financial_transactions"))
    }

    @Test fun aFixedTermLoanNeedsADueDateAndShowsItOnTheDetails() {
        addBorrower("Asha")
        launchApp(); openTab("Ledger"); tapAddLoanFab(); tap("Asha"); tap("Next")
        typeInto("Amount lent", "30000"); tap("Next")
        tap("Fixed-term loan"); tap("Next"); assertShown("Choose the date the loan is due.")
        tap("3 months"); tap("Next")
        typeInto("Interest rate (%)", "4"); tap("Next"); tap("Next")
        assertShown("Step 6 of 6"); assertShown("On the due date")
        tap("Review and create"); tapLast("Create loan")
        waitForText("Loan details"); assertShown("Due on")
        val loan = sync { container.loanRepository.observeLoans().first() }.single()
        assertEquals(LoanType.FIXED_TERM, loan.loanType); assertTrue(loan.maturityDate != null)
    }

    @Test fun aBorrowerCanBeAddedInsideTheWizardWithoutLosingProgress() {
        launchApp(); tap("Create loan")            // no borrowers yet: the Ledger offers "Add your first borrower" instead of a loan button
        tap("Add a new borrower"); typeInto("Full name", "Farhan"); tapLast("Save")
        waitForText("Farhan"); tap("Next")
        assertShown("Step 2 of 6"); assertShown("Lending to Farhan")
        assertEquals(1, count("borrowers"))
    }

    @Test fun everySupportedRatePeriodAndCompoundingOptionIsOffered() {
        addBorrower("Asha")
        launchApp(); openTab("Ledger"); tapAddLoanFab(); tap("Asha"); tap("Next")
        waitForText("Step 2 of 6"); typeInto("Amount lent", "100"); tap("Next")
        waitForText("Step 3 of 6"); tap("Next")
        waitForText("Step 4 of 6")
        listOf("Per day", "Per week", "Per month", "Per 3 months", "Per 6 months", "Per year", "Custom period").forEach { assertShown(it, substring = false) }
        tap("Compound interest")
        listOf("Daily", "Weekly", "Monthly", "Quarterly", "Half-yearly", "Yearly").forEach { assertShown(it, substring = false) }
        listOf("30-day months (30/360)", "Actual days, 365-day year", "Actual days, 360-day year", "Actual days, actual year").forEach { assertShown(it) }
        assertShown("(recommended)")
        tap("Custom period"); assertShown("Number of days")
    }

    // ======================================================= loan details
    @Test fun loanDetailsShowLiveBalancesFromTheEngine() {
        val asha = addBorrower("Asha"); addLoan(asha, 10_000)
        launchApp(); openTab("Ledger"); tap("Asha"); tapContaining("Loan of 30 Nov 2027")
        assertShown("Loan details"); assertShown("Total outstanding")
        assertShown("₹10,400.00"); assertShown("₹10,000.00"); assertShown("₹400.00")
        assertShown("Original amount lent"); assertShown("Principal still owed"); assertShown("Accrued interest"); assertShown("Repayments received")
        assertShown("4% per month"); assertShown("Simple interest"); assertShown("30-day months"); assertShown("Days since lending"); assertShown("31 days")
        assertShown("Open-ended — no maturity date.")
        listOf("Record repayment", "Settle loan", "Edit loan", "Repayments", "Transaction history").forEach { assertShown(it, substring = false) }
    }

    @Test fun aFixedTermLoanShowsPrincipalInterestAndTotalOnTheDueDate() {
        // 4% per month on 10,000 for exactly 30 days (30/360): 400 of interest, 10,400 in total on the due date.
        val asha = addBorrower("Asha")
        addLoan(asha, 10_000, lending = "2027-12-25", type = LoanType.FIXED_TERM, maturity = "2028-01-25")
        launchApp(); openTab("Ledger"); tap("Asha"); tapContaining("Loan of 25 Dec 2027")
        assertShown("On the due date, 25 Jan 2028")
        assertShown("Total interest by due date"); assertShown("Principal + interest")
        assertShown("₹10,400.00")
    }

    @Test fun aLoanWithNoRepaymentsCanBeCancelledWithAReason() {
        val asha = addBorrower("Asha"); addLoan(asha, 10_000)
        launchApp(); openTab("Ledger"); tap("Asha"); tapContaining("Loan of 30 Nov 2027")
        tap("Cancel loan")
        assertShown("Cancel this loan?")
        // A reason is mandatory: confirming without one saves nothing.
        tap("Yes, cancel loan"); assertShown("Please say why.", substring = false)
        typeInto("Reason for cancelling", "Entered by mistake, wrong person")
        // The text appears exactly as typed and the "say why" message clears as soon as typing starts.
        assertShown("Entered by mistake, wrong person"); waitForNoText("Please say why.", substring = false)
        tap("Yes, cancel loan")
        waitForText("Cancelled", substring = false)
        assertNotShown("Cancel this loan?")
        // Cancelled loans can no longer be cancelled, edited or repaid.
        assertNotShown("Cancel loan", substring = false); assertNotShown("Record repayment", substring = false)
    }

    @Test fun aLoanWithRepaymentsOffersNoCancelButton() {
        val asha = addBorrower("Asha"); val loan = addLoan(asha, 10_000)
        addRepayment(loan, 1_000, "2027-12-15")
        launchApp(); openTab("Ledger"); tap("Asha"); tapContaining("Loan of 30 Nov 2027")
        assertShown("Record repayment", substring = false)
        assertNotShown("Cancel loan", substring = false)
    }

    @Test fun anOpenEndedLoanHasNoDueDateSummary() {
        val asha = addBorrower("Asha"); addLoan(asha, 10_000)
        launchApp(); openTab("Ledger"); tap("Asha"); tapContaining("Loan of 30 Nov 2027")
        assertShown("Loan details")
        assertNotShown("Total interest by due date"); assertNotShown("Principal + interest")
    }

    @Test fun compoundLoansShowCapitalizedInterestAndTheNextCompoundingDate() {
        val asha = addBorrower("Asha"); addLoan(asha, 10_000, lending = "2027-10-31", rate = "3", compound = com.daraza.app.domain.model.CompoundingFrequency.MONTHLY)
        launchApp(); openTab("Ledger"); tap("Asha"); tapContaining("Loan of 31 Oct 2027")
        assertShown("Capitalized interest"); assertShown("Next time interest is added"); assertShown("Compound interest")
    }

    @Test fun anOverdueLoanIsClearlyFlagged() {
        val asha = addBorrower("Asha"); addLoan(asha, 1_000, lending = "2027-01-01", type = LoanType.FIXED_TERM, maturity = "2027-03-01")
        launchApp(); openTab("Ledger"); tap("Asha"); tapContaining("Loan of 1 Jan 2027")
        assertShown("This loan is overdue"); assertShown("Amount overdue"); assertShown("Overdue")
    }

    // ======================================================= repayments
    private fun openLoanDetails() { openTab("Ledger"); tap("Asha"); tapContaining("Loan of 30 Nov 2027") }

    @Test fun theUserSeesTheAllocationBeforeSavingAndMustConfirm() {
        val asha = addBorrower("Asha"); val loan = addLoan(asha, 10_000)
        launchApp(); openLoanDetails()
        tap("Record repayment"); assertShown("Payment from Asha")
        typeInto("Amount received", "2000")
        waitForText("Goes to interest"); assertShown("₹400.00"); assertShown("Goes to principal"); assertShown("₹1,600.00")
        assertShown("Remaining principal"); assertShown("₹8,400.00"); assertShown("Total still owed")
        assertEquals("previewing saves nothing", 0, count("repayments"))

        tap("Review repayment"); assertShown("Record this repayment?"); assertShown("Interest: ₹400.00 · Principal: ₹1,600.00")
        assertEquals(0, count("repayments"))
        tap("Cancel"); assertEquals("cancelling saves nothing", 0, count("repayments"))
        tap("Review repayment"); tap("Yes, save it")

        waitForText("Loan details"); assertShown("Repayment recorded"); assertShown("₹8,400.00")
        assertEquals(1, count("repayments"))
        val saved = sync { container.repaymentRepository.getRepayments(loan.id).getOrThrow() }.single()
        assertEquals(40_000L, saved.allocationToInterest.amountInPaise); assertEquals(160_000L, saved.allocationToPrincipal.amountInPaise)
    }

    @Test fun anOverpaymentIsExplainedAndCannotBeConfirmed() {
        val asha = addBorrower("Asha"); addLoan(asha, 10_000)
        launchApp(); openLoanDetails(); tap("Record repayment")
        typeInto("Amount received", "20000")
        assertShown("exceeds the amount outstanding")
        tap("Review repayment"); assertNotShown("Record this repayment?")
        assertEquals(0, count("repayments"))
    }

    @Test fun payingTheFullAmountOffersSettlementWithTheExactFigure() {
        val asha = addBorrower("Asha"); addLoan(asha, 10_000)
        launchApp(); openLoanDetails(); tap("Settle loan")
        assertShown("Settle loan"); assertShown("10400.00"); assertShown("This repayment settles the loan in full.")
        tap("Review settlement"); assertShown("Settle this loan?"); assertShown("₹10,400.00")
        tap("Settle loan now")
        waitForText("This loan is settled"); assertShown("Loan settled"); assertShown("Fully repaid on 31 Dec 2027")
        assertShown("No more repayments can be recorded.")
        assertNotShown("Record repayment")
        assertEquals(LoanStatus.SETTLED, sync { container.loanRepository.observeLoans().first() }.single().status)
        assertEquals(1, count("repayments"))
    }

    @Test fun aRepaymentCanBeCorrectedWithAReasonAndTheHistoryKeepsBoth() {
        val asha = addBorrower("Asha"); val loan = addLoan(asha, 10_000); addRepayment(loan, 1_000, "2027-12-31")
        launchApp(); openLoanDetails(); tap("Repayments")
        waitForText("Repayments"); tapContaining("31 Dec 2027")
        assertShown("Correct this repayment"); tap("Correct this repayment")
        assertShown("Correct repayment"); replaceText("Amount received", "2000")
        tap("Review repayment"); assertShown("Please say why.")
        typeInto("Reason for the correction", "amount was wrong"); tap("Review repayment"); tap("Yes, save it")
        waitForText("Repayment corrected")
        val all = sync { container.repaymentRepository.getRepayments(loan.id).getOrThrow() }
        assertEquals(2, all.size); assertTrue(all[0].isReversed); assertFalse(all[1].isReversed)
    }

    @Test fun undoingARepaymentNeedsAReasonAndKeepsTheTypedTextIntact() {
        val asha = addBorrower("Asha"); val loan = addLoan(asha, 10_000); addRepayment(loan, 1_000, "2027-12-31")
        launchApp(); openLoanDetails(); tap("Repayments")
        waitForText("Repayments"); tapContaining("31 Dec 2027")
        tap("Undo this repayment"); assertShown("Undo this repayment?")
        // The sheet's own button and the dialog's confirm share a label; the dialog's is the last one on screen.
        val confirmIndex = { texts("Undo this repayment", substring = false).fetchSemanticsNodes().size - 1 }
        tap("Undo this repayment", index = confirmIndex()); assertShown("Please say why.", substring = false)
        typeInto("Reason for the correction", "paid twice by mistake")
        assertShown("paid twice by mistake"); waitForNoText("Please say why.", substring = false)
        tap("Undo this repayment", index = confirmIndex())
        waitForText("Reversed")
        val all = sync { container.repaymentRepository.getRepayments(loan.id).getOrThrow() }
        assertTrue(all.single().isReversed)
    }

    @Test fun reversedRepaymentsStayVisibleInTheHistory() {
        val asha = addBorrower("Asha"); val loan = addLoan(asha, 10_000); val r = addRepayment(loan, 1_000, "2027-12-31")
        sync { container.repaymentRepository.reverseRepayment(r.id, "test").getOrThrow() }
        launchApp(); openLoanDetails(); tap("Repayments")
        waitForText("Reversed"); assertShown("₹1,000.00")
    }

    @Test fun theTransactionHistoryIsAnAuditTrail() {
        val asha = addBorrower("Asha"); val loan = addLoan(asha, 10_000); addRepayment(loan, 1_000, "2027-12-31")
        launchApp(); openLoanDetails(); tap("Transaction history")
        waitForText("Repayment received"); assertShown("Loan created"); assertShown("Happened")
        assertNotShown("Interest added up")     // bookkeeping lines are hidden by default
        rule.onNodeWithText("Show interest entries").performClick()
    }

    // ======================================================= editing and rate change
    @Test fun editingTheTermsExplainsTheEffectAndRequiresConfirmation() {
        val asha = addBorrower("Asha"); val loan = addLoan(asha, 10_000)
        launchApp(); openLoanDetails(); tap("Edit loan")
        assertShown("You can change the amount"); replaceText("Amount lent", "12000")
        tap("Save"); assertShown("Save these changes?"); assertShown("Interest will be worked out again")
        tap("Cancel"); assertEquals(rs(10_000), sync { container.loanRepository.getLoan(loan.id).getOrThrow() }.principal.amountInPaise)
    }

    @Test fun financialTermsAreLockedOnceARepaymentExists() {
        val asha = addBorrower("Asha"); val loan = addLoan(asha, 10_000); addRepayment(loan, 100, "2027-12-31")
        launchApp(); openLoanDetails(); tap("Edit loan")
        assertShown("locked because repayments have been recorded"); assertNotShown("Amount lent (")
    }

    @Test fun aRateChangeExplainsThatThePastStaysAsItWas() {
        val asha = addBorrower("Asha"); val loan = addLoan(asha, 10_000)
        launchApp(); openLoanDetails(); tap("Edit loan"); tap("Change interest rate")
        assertShown("Current rate: 4% per month"); typeInto("New interest rate (%)", "")
        rule.onNode(androidx.compose.ui.test.hasText("New interest rate (%)") and androidx.compose.ui.test.hasSetTextAction())
            .performTextReplacement("6")
        tap("Review change"); assertShown("Change the interest rate?"); assertShown("stays exactly as it is"); assertShown("is 6% per month")
        assertEquals(1, sync { container.loanRepository.getInterestConfigurations(loan.id).getOrThrow() }.size)   // not applied yet
        tap("Apply change"); waitForText("Interest rate changed")
        assertEquals(2, sync { container.loanRepository.getInterestConfigurations(loan.id).getOrThrow() }.size)
    }

    // ======================================================= the dashboard is live
    @Test fun theDashboardShowsRealTotalsAndUpdatesWhenAPaymentIsRecorded() {
        val asha = addBorrower("Asha"); val l1 = addLoan(asha, 10_000); addLoan(asha, 5_000, rate = "2")
        launchApp()
        waitForText("₹15,500.00"); assertShown("Principal outstanding"); assertShown("₹15,000.00"); assertShown("Interest accrued"); assertShown("₹500.00")
        assertShown("Active loans"); assertShown("Overdue loans"); assertShown("Repayments received")
        assertShown("Loan created"); assertShown("Asha")
        addRepayment(l1, 2_000, "2027-12-31")        // recorded behind the screen's back
        waitForText("₹13,500.00"); assertShown("₹2,000.00")
        assertShown("Repayment received")
    }

    @Test fun settledLoansDropOutOfTheOutstandingTotal() {
        val asha = addBorrower("Asha"); val l = addLoan(asha, 10_000); addLoan(asha, 5_000, rate = "2")
        sync { container.loanRepository.settleLoan(l.id, d("2027-12-31")).getOrThrow() }
        launchApp(); waitForText("₹5,100.00"); assertNotShown("₹15,500.00")
    }

    @Test fun stage1AssistantAndSettingsStillWork() {
        launchApp(); openTab("Assistant"); assertShown("Hello! I'm Daraza."); assertShown("Add your Gemini key to start chatting")
        openTab("Settings"); assertShown("Text size"); assertShown("Indian Rupee (INR)")
        assertShown("App interface"); assertShown("Hindi & English")
        assertShown("Import / Export"); assertShown("CSV, XLSX")
        assertNotShown("Sync Across Devices")
        assertNotShown("Bengali"); assertNotShown("Assamese")
        assertNotShown("Coming in a later update")
        assertShown("Debug build")
        assertNotShown("App stages"); assertNotShown("Stage ")

        tap("Import / Export")
        assertShown("Export as Excel (.xlsx)"); assertShown("Export as CSV (.csv)")
        assertShown("Import from Excel (.xlsx)"); assertShown("Import from CSV (.csv)")
    }

    @Test fun shareSummaryOffersImageAndTextOptions() {
        val asha = addBorrower("Asha", "98765 43210"); addLoan(asha, 10_000)
        launchApp(); openTab("Ledger"); tap("Asha")
        tap("Share summary")
        assertShown("Share as image"); assertShown("Share as text")
    }

    @Test fun appInterfaceDefaultsToEnglishAndSwitchesToHindi() {
        launchApp(); openTab("Settings")
        assertShown("App interface"); assertShown("Settings")
        tap("हिन्दी (Hindi)")
        waitForText("सेटिंग्स"); assertShown("ऐप की भाषा"); assertShown("हिन्दी और अंग्रेज़ी")
        assertShown("होम"); assertShown("खाता")
        tap("English")
        waitForText("Settings"); assertShown("Home"); assertShown("Ledger")
    }
}
