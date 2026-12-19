package com.daraza.app.data

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.daraza.app.data.backup.LedgerSpreadsheetService
import com.daraza.app.data.backup.SpreadsheetExportResult
import com.daraza.app.data.backup.SpreadsheetImportResult
import com.daraza.app.domain.error.getOrThrow
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.DayCountConvention
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.NewBorrower
import com.daraza.app.domain.model.NewRepayment
import com.daraza.app.domain.model.PaymentMethod
import com.daraza.app.domain.model.RepaymentAllocation
import com.daraza.app.domain.repository.NewLoanRequest
import com.daraza.app.ui.TestAppContainer
import com.daraza.app.util.ShareCardRow
import com.daraza.app.util.ShareCardSpec
import com.daraza.app.util.SummaryShareHelper
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDate
import java.util.zip.ZipInputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LedgerSpreadsheetAndShareTest {

    private fun seedContainer(): TestAppContainer = TestAppContainer().also { c ->
        runBlocking {
            val b = c.borrowerRepository.createBorrower(NewBorrower("राहुल शर्मा", "9876543210", notes = "shopkeeper")).getOrThrow()
            val lendingDate = LocalDate.of(2027, 11, 1)
            val cfg = InterestConfiguration(
                id = "",
                calculationType = InterestCalculationType.SIMPLE,
                rate = BigDecimal("4"),
                ratePeriod = InterestRatePeriod.MONTHLY,
                dayCountConvention = DayCountConvention.THIRTY_360,
                compoundingFrequency = CompoundingFrequency.NONE,
                repaymentAllocation = RepaymentAllocation.INTEREST_FIRST,
                effectiveDate = lendingDate,
                createdAt = Instant.now(c.clock),
            )
            val loan = c.loanRepository.createLoanWithConfiguration(
                NewLoanRequest(
                    requestId = "seed-loan-1",
                    borrowerId = b.id,
                    principal = Money.ofRupees(30_000),
                    lendingDate = lendingDate,
                    loanType = LoanType.OPEN_ENDED,
                    maturityDate = null,
                    configuration = cfg,
                    notes = "stock purchase",
                ),
            ).getOrThrow()
            c.repaymentRepository.recordRepayment(
                NewRepayment(
                    loanId = loan.id,
                    amount = Money.ofRupees(5_000),
                    repaymentDate = LocalDate.of(2027, 12, 1),
                    paymentMethod = PaymentMethod.UPI,
                    reference = "UPI-101",
                ),
            ).getOrThrow()
        }
    }

    private fun service(c: TestAppContainer) = LedgerSpreadsheetService(
        portfolio = c.portfolioRepository,
        borrowers = c.borrowerRepository,
        loans = c.loanRepository,
        repayments = c.repaymentRepository,
        clock = c.clock,
    )

    @Test
    fun csvExportAndImportRoundTripsIntoFreshDatabaseWithoutDuplicates() = runBlocking {
        val source = seedContainer()
        val csvOut = ByteArrayOutputStream()
        val exported = service(source).exportCsv(csvOut) as SpreadsheetExportResult.Success
        assertEquals(1, exported.borrowers)
        assertEquals(1, exported.loans)
        assertEquals(1, exported.repayments)

        val csvHeader = csvOut.toString(StandardCharsets.UTF_8.name()).lineSequence().first().removePrefix("\uFEFF")
        assertTrue(csvHeader.contains("Borrower Name"))
        assertTrue(csvHeader.contains("Interest Rate (%)"))
        assertFalse(csvHeader.contains("borrower_name"))
        assertFalse(csvHeader.contains("rate_percent"))

        val target = TestAppContainer()
        val imported = service(target).importCsv(ByteArrayInputStream(csvOut.toByteArray())) as SpreadsheetImportResult.Success
        assertEquals(1, imported.borrowersImported)
        assertEquals(1, imported.loansImported)
        assertEquals(1, imported.repaymentsImported)

        val borrowers = target.borrowerRepository.observeBorrowers(includeArchived = true).first()
        val loans = target.loanRepository.observeLoans().first()
        assertEquals("राहुल शर्मा", borrowers.single().name)
        assertEquals(30_000_00L, loans.single().principal.amountInPaise)
        val reps = target.repaymentRepository.getRepayments(loans.single().id).getOrThrow()
        assertEquals(5_000_00L, reps.single().amount.amountInPaise)

        // Importing again skips matching duplicates cleanly
        val reimport = service(target).importCsv(ByteArrayInputStream(csvOut.toByteArray())) as SpreadsheetImportResult.Success
        assertEquals(0, reimport.borrowersImported)
        assertEquals(0, reimport.loansImported)
        assertEquals(0, reimport.repaymentsImported)
    }

    @Test
    fun xlsxExportAndImportRoundTripsIntoFreshDatabase() = runBlocking {
        val source = seedContainer()
        val xlsxOut = ByteArrayOutputStream()
        val exported = service(source).exportXlsx(xlsxOut) as SpreadsheetExportResult.Success
        assertEquals(1, exported.borrowers)
        assertEquals(1, exported.loans)
        assertEquals(1, exported.repayments)

        val sheetXml = buildString {
            ZipInputStream(ByteArrayInputStream(xlsxOut.toByteArray())).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (e.name == "xl/worksheets/sheet2.xml") append(zip.readBytes().toString(StandardCharsets.UTF_8))
                    zip.closeEntry()
                }
            }
        }
        assertTrue(sheetXml.contains("Borrower Name"))
        assertTrue(sheetXml.contains("Principal (INR)"))
        assertTrue(sheetXml.contains("30/360"))
        assertFalse(sheetXml.contains("borrower_name"))
        assertFalse(sheetXml.contains("principal_inr"))

        val target = TestAppContainer()
        val imported = service(target).importXlsx(ByteArrayInputStream(xlsxOut.toByteArray())) as SpreadsheetImportResult.Success
        assertEquals(1, imported.borrowersImported)
        assertEquals(1, imported.loansImported)
        assertEquals(1, imported.repaymentsImported)

        val borrowers = target.borrowerRepository.observeBorrowers(includeArchived = true).first()
        val loans = target.loanRepository.observeLoans().first()
        assertEquals("राहुल शर्मा", borrowers.single().name)
        assertEquals(30_000_00L, loans.single().principal.amountInPaise)
    }

    @Test
    fun summaryShareRendersBitmapAndCreatesFileProviderUri() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val spec = ShareCardSpec(
            brandTitle = "Daraza",
            headerTitle = "Ravi Sharma",
            headerSubtitle = "+91 98765 43210",
            highlightLabel = "Total outstanding",
            highlightValue = "₹30,000.00",
            rows = listOf(
                ShareCardRow("Total lent", "₹50,000.00"),
                ShareCardRow("Repayments received", "₹20,000.00", emphasizeValue = true),
            ),
            footer = "Prepared with Daraza · As of 19 Dec 2026",
            subject = "Loan summary for Ravi Sharma",
            plainTextBody = "Total outstanding: ₹30,000.00",
        )
        val bmp = SummaryShareHelper.renderCardBitmap(context, spec)
        assertTrue(bmp.width == 1080 && bmp.height > 400)
        val uri = SummaryShareHelper.writePngAndGetUri(context, bmp)
        bmp.recycle()
        assertEquals("content", uri.scheme)
        assertTrue(uri.toString().contains(".fileprovider"))
    }

    @Test
    fun legacySnakeCaseCsvStillImportsCleanly() = runBlocking {
        val legacyCsv = """
            record_type,borrower_name,phone,amount_inr,date,loan_type,interest_type,rate_percent,rate_period,day_count,compounding,allocation
            BORROWER,Meera Das,9876500000,,,,,,,,,
            LOAN,Meera Das,9876500000,15000,2027-10-01,OPEN_ENDED,SIMPLE,3,MONTHLY,THIRTY_360,NONE,INTEREST_FIRST
        """.trimIndent()
        val target = TestAppContainer()
        val imported = service(target).importCsv(ByteArrayInputStream(legacyCsv.toByteArray(StandardCharsets.UTF_8))) as SpreadsheetImportResult.Success
        assertEquals(1, imported.borrowersImported)
        assertEquals(1, imported.loansImported)
    }
}

