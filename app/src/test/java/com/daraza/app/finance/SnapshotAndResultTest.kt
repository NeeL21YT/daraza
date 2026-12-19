package com.daraza.app.finance

import com.daraza.app.domain.error.DomainError
import com.daraza.app.domain.error.DomainException
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.error.asFailure
import com.daraza.app.domain.error.asSuccess
import com.daraza.app.domain.error.domainCatching
import com.daraza.app.domain.error.errorOrNull
import com.daraza.app.domain.error.flatMap
import com.daraza.app.domain.error.getOrNull
import com.daraza.app.domain.error.getOrThrow
import com.daraza.app.domain.error.map
import com.daraza.app.domain.finance.AdjustmentEvent
import com.daraza.app.domain.finance.RepaymentEvent
import com.daraza.app.finance.Fx.d
import com.daraza.app.finance.Fx.rs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SnapshotAndResultTest {
    private val loan = Fx.loan(rs(10_000), "2027-01-01")
    private val cfg = Fx.config("4", "2027-01-01")

    @Test fun `events are ordered by date then recording time then kind then id`() {
        val s = Fx.snapshot(
            loan, cfg,
            repayments = listOf(
                Fx.repayment("r-late", "2027-03-01", 0, 100, seq = 1),
                Fx.repayment("r-b", "2027-02-01", 0, 100, seq = 5),
                Fx.repayment("r-a", "2027-02-01", 0, 100, seq = 3),
                Fx.repayment("r-same-a", "2027-02-10", 0, 100, seq = 7),
            ),
            adjustments = listOf(Fx.adjustment("adj", "2027-02-10", 10, seq = 7)),
        )
        assertEquals(listOf("r-a", "r-b", "adj", "r-same-a", "r-late"), s.events().map { it.id })
    }

    @Test fun `reversed entries are excluded`() {
        val s = Fx.snapshot(loan, cfg,
            repayments = listOf(Fx.repayment("keep", "2027-02-01", 0, 100, seq = 1), Fx.repayment("gone", "2027-02-02", 0, 100, seq = 2, reversedAtSeq = 3)),
            adjustments = listOf(Fx.adjustment("adj-gone", "2027-02-03", 5, seq = 4, reversedAtSeq = 5)))
        assertEquals(listOf("keep"), s.events().map { it.id })
    }

    @Test fun `known at an instant includes later reversed entries and ignores later recorded ones`() {
        val s = Fx.snapshot(loan, cfg, repayments = listOf(
            Fx.repayment("a", "2027-02-01", 0, 100, seq = 10, reversedAtSeq = 30),
            Fx.repayment("b", "2027-02-02", 0, 100, seq = 25),
        ))
        assertEquals(listOf<String>(), s.events(Fx.T0.plusSeconds(5)).map { it.id })
        assertEquals(listOf("a"), s.events(Fx.T0.plusSeconds(20)).map { it.id })
        assertEquals(listOf("a", "b"), s.events(Fx.T0.plusSeconds(26)).map { it.id })
        assertEquals(listOf("b"), s.events(Fx.T0.plusSeconds(31)).map { it.id })
    }

    @Test fun `events carry the stored allocation not a recomputed one`() {
        val s = Fx.snapshot(loan, cfg, repayments = listOf(Fx.repayment("a", "2027-02-01", 123, 456)))
        assertEquals(RepaymentEvent("a", d("2027-02-01"), 123, 456), s.events().single())
        val adj = Fx.snapshot(loan, cfg, adjustments = listOf(Fx.adjustment("x", "2027-02-01", -50)))
        assertEquals(AdjustmentEvent("x", d("2027-02-01"), -50), adj.events().single())
    }

    @Test fun `configurations created after the known instant are ignored except the initial one`() {
        val later = Fx.config("6", "2027-01-01", id = "cfg-2", effective = "2027-03-01").copy(createdAt = Fx.T0.plusSeconds(100))
        val s = Fx.snapshot(loan, cfg, later)
        assertEquals(2, s.configurations().size)
        assertEquals(1, s.configurations(Fx.T0.plusSeconds(50)).size)
        assertEquals(2, s.configurations(Fx.T0.plusSeconds(150)).size)
    }

    // ---- DomainResult helpers
    @Test fun `result helpers`() {
        val ok: DomainResult<Int> = 2.asSuccess()
        val bad: DomainResult<Int> = DomainError.LoanNotFound("x").asFailure()
        assertEquals(4, ok.map { it * 2 }.getOrThrow())
        assertEquals(DomainError.LoanNotFound("x"), bad.map { it * 2 }.errorOrNull())
        assertEquals(3, ok.flatMap { (it + 1).asSuccess() }.getOrNull())
        assertNull(bad.getOrNull())
        assertNull(ok.errorOrNull())
        try { bad.getOrThrow(); fail() } catch (e: DomainException) { assertEquals(DomainError.LoanNotFound("x"), e.error) }
    }

    @Test fun `domainCatching converts domain exceptions and arithmetic overflow`() {
        assertEquals(DomainError.FinancialOverflow, domainCatching { Math.addExact(Long.MAX_VALUE, 1L) }.errorOrNull())
        assertEquals(DomainError.BorrowerNotFound("b"), domainCatching<Int> { throw DomainException(DomainError.BorrowerNotFound("b")) }.errorOrNull())
        assertTrue(domainCatching { 1 } is DomainResult.Success)
    }

    @Test fun `every error has a human readable message`() {
        val errors = listOf(
            DomainError.InvalidLoanAmount(0), DomainError.InvalidRepaymentAmount(0), DomainError.RepaymentExceedsBalance(2, 1), DomainError.FinancialOverflow,
            DomainError.InvalidCurrency("X"), DomainError.CurrencyMismatch("INR", "USD"), DomainError.InvalidInterestRate("r"), DomainError.InvalidInterestConfiguration("c"),
            DomainError.InterestConfigurationNotFound("i"), DomainError.InterestConfigurationInUse("i"), DomainError.InvalidMaturityDate("m"),
            DomainError.DateBeforeLendingDate(d("2027-01-01"), d("2027-02-01")), DomainError.DateInFuture(d("2027-02-01"), d("2027-01-01")),
            DomainError.OutOfOrderEntry(d("2027-01-01"), d("2027-02-01")), DomainError.DateOutOfRange("d"), DomainError.InvalidBorrower("b"),
            DomainError.BorrowerNotFound("b"), DomainError.BorrowerArchived("b"), DomainError.LoanNotFound("l"), DomainError.RepaymentNotFound("r"),
            DomainError.LoanAlreadySettled("l"), DomainError.LoanNotActive("l", "DRAFT"), DomainError.LoanHasFinancialHistory("l"),
            DomainError.ConcurrentModification("l"), DomainError.DuplicateTransaction("t"), DomainError.RepaymentAlreadyReversed("r"),
            DomainError.ReversalNotAllowed("x"), DomainError.InvalidAdjustment("a"), DomainError.InconsistentHistory("h"), DomainError.StorageFailure("s"),
        )
        errors.forEach { assertTrue("${it::class.simpleName} has a message", it.message.isNotBlank()) }
    }
}
