package com.daraza.app.ui

import android.graphics.Bitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToLog
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.platform.app.InstrumentationRegistry
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.LoanType
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Opt-in visual tour (run with `-Pandroid.testInstrumentationRunnerArguments.screenshots=true`): seeds realistic data through the real
 * repositories, walks the real UI and writes PNGs to the app's external files directory for human review. Skipped in normal runs.
 */
class ScreenshotTour : UiTestBase() {
    private fun enabled() = assumeTrue(InstrumentationRegistry.getArguments().getString("screenshots") == "true")

    private fun shot(name: String) {
        rule.waitForIdle()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "screens").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun seed() {
        val asha = addBorrower("Asha Devi", "98765 43210"); val bilal = addBorrower("Bilal Khan"); addBorrower("Chirag Patel")
        val active = addLoan(asha, 10_000, lending = "2027-10-31", rate = "3", compound = CompoundingFrequency.MONTHLY)
        addLoan(asha, 30_000, lending = "2027-01-01", type = LoanType.FIXED_TERM, maturity = "2027-04-01")
        addRepayment(active, 2_000, "2027-12-15")
        val settled = addLoan(bilal, 5_000, lending = "2027-11-30", rate = "2")
        sync { container.loanRepository.settleLoan(settled.id, d("2027-12-31")) }
    }

    @Test fun lightTour() {
        enabled(); seed(); launchApp()
        waitForText("Overview"); shot("01_dashboard")
        openTab("Ledger"); waitForText("Asha Devi"); shot("02_ledger")
        tap("Asha Devi"); waitForText("Total outstanding"); shot("03_borrower")
        tapContaining("Loan of 31 Oct 2027"); waitForText("Capitalized interest"); shot("04_loan_details")
        tap("Record repayment"); replaceText("Amount received", "3000"); waitForText("Goes to interest"); shot("05_repayment_preview")
        tap("Review repayment"); waitForText("Record this repayment?"); shot("06_repayment_confirm")
        tap("Cancel"); back(); tap("Repayments"); waitForText("Interest"); shot("07_repayment_history")
        back(); tap("Transaction history"); waitForText("Loan created"); shot("08_transactions")
        back(); back(); back()
        openTab("Ledger"); waitForText("Asha Devi"); tapAddLoanFab(); waitForText("Step 1 of 6"); tap("Asha Devi"); shot("09_wizard_borrower"); tap("Next")
        replaceText("Amount lent", "25000"); shot("10_wizard_amount"); tap("Next"); tap("Fixed-term loan"); tap("3 months"); shot("11_wizard_type"); tap("Next")
        typeInto("Interest rate (%)", "2"); shot("12_wizard_interest"); tap("Next"); shot("13_wizard_allocation"); tap("Next")
        waitForText("An estimate only"); shot("14_wizard_review"); tap("Review and create"); waitForText("Create this loan?"); shot("15_wizard_confirm")
    }

    @Test fun darkTour() {
        enabled(); seed(); launchApp(dark = true)
        waitForText("Overview"); shot("20_dashboard_dark")
        openTab("Ledger"); waitForText("Asha Devi"); shot("21_ledger_dark")
        tap("Asha Devi"); tapContaining("Loan of 1 Jan 2027"); waitForText("This loan is overdue"); shot("22_overdue_dark")
    }
}
