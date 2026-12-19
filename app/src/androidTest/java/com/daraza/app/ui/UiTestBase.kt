package com.daraza.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.daraza.app.DarazaApp
import com.daraza.app.core.common.LocalAppContainer
import com.daraza.app.domain.error.getOrThrow
import com.daraza.app.domain.model.Borrower
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.Loan
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.NewBorrower
import com.daraza.app.domain.model.NewRepayment
import com.daraza.app.domain.model.PaymentMethod
import com.daraza.app.domain.repository.NewLoanRequest
import com.daraza.app.ui.theme.DarazaTheme
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule

/** Runs the real [DarazaApp] (real navigation, ViewModels, repositories and Room) over an in-memory database. */
abstract class UiTestBase {
    @get:Rule val rule = createComposeRule()
    protected lateinit var container: TestAppContainer

    @Before fun createContainer() { container = TestAppContainer() }
    @After fun closeContainer() { container.close() }

    protected fun launchApp(dark: Boolean = false) {
        rule.setContent {
            CompositionLocalProvider(LocalAppContainer provides container) { DarazaTheme(darkTheme = dark) { DarazaApp() } }
        }
    }

    // ---------- seeding through the real repositories
    protected fun <T> sync(block: suspend () -> T): T = runBlocking { block() }
    protected fun rs(rupees: Long) = rupees * 100
    protected fun d(iso: String): LocalDate = LocalDate.parse(iso)

    protected fun addBorrower(name: String, phone: String? = null): Borrower =
        sync { container.borrowerRepository.createBorrower(NewBorrower(name, phoneNumber = phone)).getOrThrow() }

    protected fun addLoan(
        borrower: Borrower, rupees: Long = 10_000, lending: String = "2027-11-30", rate: String = "4",
        type: LoanType = LoanType.OPEN_ENDED, maturity: String? = null, compound: CompoundingFrequency = CompoundingFrequency.NONE,
    ): Loan = sync {
        val cfg = InterestConfiguration(
            id = "", calculationType = if (compound == CompoundingFrequency.NONE) InterestCalculationType.SIMPLE else InterestCalculationType.COMPOUND,
            rate = BigDecimal(rate), ratePeriod = InterestRatePeriod.MONTHLY, compoundingFrequency = compound,
            effectiveDate = d(lending), createdAt = container.clock.instant(),
        )
        container.loanRepository.createLoanWithConfiguration(
            NewLoanRequest(UUID.randomUUID().toString(), borrower.id, Money(rs(rupees)), d(lending), type, maturity?.let(::d), cfg),
        ).getOrThrow()
    }

    protected fun addRepayment(loan: Loan, rupees: Long, date: String) = sync {
        container.repaymentRepository.recordRepayment(NewRepayment(loan.id, Money(rs(rupees)), d(date), PaymentMethod.CASH)).getOrThrow()
    }

    protected fun count(table: String): Long =
        container.db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use { it.moveToFirst(); it.getLong(0) }

    // ---------- interaction helpers
    protected fun texts(text: String, substring: Boolean = false) = rule.onAllNodesWithText(text, substring = substring)

    /** Lazy lists only compose visible rows: scroll every scrollable container towards [text] if it is not on screen yet. */
    private fun scrollTowards(text: String, substring: Boolean) {
        val matcher = hasText(text, substring = substring)
        val scrollables = rule.onAllNodes(hasScrollAction())
        val n = scrollables.fetchSemanticsNodes().size
        for (i in 0 until n) runCatching { scrollables[i].performScrollToNode(matcher) }
    }

    protected fun waitForText(text: String, substring: Boolean = true, timeoutMs: Long = 8_000) {
        try {
            rule.waitUntil(timeoutMs) {
                if (texts(text, substring).fetchSemanticsNodes().isEmpty()) scrollTowards(text, substring)
                texts(text, substring).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            // Say WHAT was missing and what the screen actually showed, so a failure is diagnosable from the report alone.
            val onScreen = Regex("Text = '\\[(.*?)\\]'").findAll(rule.onRoot().printToString(maxDepth = 14)).map { it.groupValues[1] }.distinct().take(60).toList()
            throw AssertionError("Expected text '$text' (substring=$substring) never appeared. On screen: $onScreen")
        }
    }

    protected fun waitForNoText(text: String, substring: Boolean = true, timeoutMs: Long = 8_000) {
        rule.waitUntil(timeoutMs) { texts(text, substring).fetchSemanticsNodes().isEmpty() }
    }

    protected fun assertShown(text: String, substring: Boolean = true) {
        waitForText(text, substring); texts(text, substring).onFirst().assertExists()
    }

    protected fun assertNotShown(text: String, substring: Boolean = true) {
        check(texts(text, substring).fetchSemanticsNodes().isEmpty()) { "'$text' should not be on screen" }
    }

    private fun SemanticsNodeInteraction.scrollThenClick() {
        runCatching { performScrollTo() }
        performClick()
    }

    /** Clicks the first (or [index]th) node whose full text is [text]. */
    protected fun tap(text: String, index: Int = 0) {
        waitForText(text, substring = false)
        texts(text, substring = false)[index].scrollThenClick()
    }

    protected fun tapLast(text: String) {
        waitForText(text, substring = false)
        texts(text, substring = false).onLast().scrollThenClick()
    }

    protected fun tapContaining(text: String) {
        waitForText(text, substring = true)
        texts(text, substring = true).onFirst().scrollThenClick()
    }

    protected fun typeInto(label: String, value: String) {
        waitForText(label, substring = false)
        rule.onNode(hasText(label) and androidx.compose.ui.test.hasSetTextAction()).apply { runCatching { performScrollTo() } }.performTextInput(value)
    }

    /** Replaces (not appends to) the text of the field with the given label. */
    protected fun replaceText(label: String, value: String) {
        waitForText(label, substring = false)
        rule.onNode(hasText(label) and androidx.compose.ui.test.hasSetTextAction()).apply { runCatching { performScrollTo() } }.performTextReplacement(value)
    }

    protected fun searchFor(text: String) { rule.onNodeWithTag("borrower-search").performTextReplacement(text) }

    /** The Ledger's floating "Add loan" button, found by its accessibility label (which is how a screen reader finds it). */
    protected fun tapAddLoanFab() {
        rule.waitUntil(8_000) { rule.onAllNodes(hasContentDescription("Add loan")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(hasContentDescription("Add loan")).performClick()
    }

    protected fun back() { rule.onNodeWithContentDescription("Back").performClick() }

    protected fun openTab(label: String) { rule.onNodeWithText(label).performClick() }
}
