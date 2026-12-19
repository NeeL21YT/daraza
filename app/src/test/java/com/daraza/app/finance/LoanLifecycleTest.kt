package com.daraza.app.finance

import com.daraza.app.domain.error.DomainError
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.error.getOrThrow
import com.daraza.app.domain.finance.LoanBalanceCalculator
import com.daraza.app.domain.finance.LoanMaturityCalculator
import com.daraza.app.domain.finance.LoanSettlementCalculator
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanType
import com.daraza.app.finance.Fx.balance
import com.daraza.app.finance.Fx.d
import com.daraza.app.finance.Fx.rs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoanLifecycleTest {

    // ---- scenario 2: Amit, ₹30,000, 1 Jan 2027, 4% monthly, fixed-term, matures 1 Apr 2027
    private fun amit(asOf: String, overdue: String? = null, repayments: List<com.daraza.app.domain.model.Repayment> = emptyList()) =
        balance(rs(30_000), "2027-01-01", asOf, "4", type = LoanType.FIXED_TERM, maturity = "2027-04-01", overdue = overdue, repayments = repayments)

    @Test fun `Amit before maturity is active`() {
        val b = amit("2027-03-31")
        assertEquals(LoanStatus.ACTIVE, b.status)
        assertEquals(356_000L, b.totalInterest.amountInPaise)
        assertEquals(0L, b.amountOverdue.amountInPaise)
    }

    @Test fun `Amit on the maturity date is matured and owes the full three months`() {
        val b = amit("2027-04-01")
        assertEquals(LoanStatus.MATURED, b.status)
        assertEquals(360_000L, b.totalInterest.amountInPaise)
        assertEquals(0L, b.amountOverdue.amountInPaise)
    }

    @Test fun `Amit after maturity is overdue and keeps accruing at the standard rate when no penalty rate is set`() {
        val day = amit("2027-04-02")
        assertEquals(LoanStatus.OVERDUE, day.status)
        assertEquals(364_000L, day.totalInterest.amountInPaise)
        assertEquals(day.totalOutstanding, day.amountOverdue)
        assertFalse(day.effectiveRate.isOverdueRate)
        assertEquals(416_000L, amit("2027-04-15").totalInterest.amountInPaise)
        assertEquals(480_000L, amit("2027-05-01").totalInterest.amountInPaise)
        assertEquals(720_000L, amit("2027-07-01").totalInterest.amountInPaise)
    }

    @Test fun `Amit overdue interest never silently stops and the loan is never auto settled`() {
        val b = amit("2030-01-01")
        assertEquals(LoanStatus.OVERDUE, b.status)
        assertTrue(b.totalInterest.amountInPaise > 0)
        assertEquals(rs(30_000), b.outstandingPrincipal.amountInPaise)
    }

    @Test fun `Amit with an overdue rate of 6 percent a month replaces the standard rate only after maturity`() {
        assertEquals(356_000L, amit("2027-03-31", overdue = "6").totalInterest.amountInPaise)
        assertEquals(360_000L, amit("2027-04-01", overdue = "6").totalInterest.amountInPaise) // maturity day: still standard
        assertEquals(366_000L, amit("2027-04-02", overdue = "6").totalInterest.amountInPaise)
        assertEquals(444_000L, amit("2027-04-15", overdue = "6").totalInterest.amountInPaise) // 3,600 + 14 days at 6%
        assertEquals(540_000L, amit("2027-05-01", overdue = "6").totalInterest.amountInPaise)
    }

    @Test fun `the effective rate reflects the overdue policy`() {
        val before = amit("2027-03-31", overdue = "6")
        assertEquals(java.math.BigDecimal("4"), before.effectiveRate.ratePercent)
        assertFalse(before.effectiveRate.isOverdueRate)
        val after = amit("2027-04-15", overdue = "6")
        assertEquals(java.math.BigDecimal("6"), after.effectiveRate.ratePercent)
        assertTrue(after.effectiveRate.isOverdueRate)
    }

    @Test fun `a disabled overdue rate is never applied`() {
        val b = amit("2027-04-15", overdue = null)
        assertFalse(b.effectiveRate.isOverdueRate)
        assertEquals(java.math.BigDecimal("4"), b.effectiveRate.ratePercent)
    }

    @Test fun `overdue rate does not touch interest accrued before maturity`() {
        // same up to maturity regardless of overdue policy: no retroactive change
        assertEquals(amit("2027-04-01").totalInterest, amit("2027-04-01", overdue = "9").totalInterest)
    }

    // ---- Example A: 17 Dec 2026 -> 17 Apr 2027, four months
    @Test fun `example A four month fixed-term accrues 4 months of interest at maturity`() {
        val b = balance(rs(30_000), "2026-12-17", "2027-04-17", "4", type = LoanType.FIXED_TERM, maturity = "2027-04-17")
        assertEquals(480_000L, b.totalInterest.amountInPaise)
        assertEquals(LoanStatus.MATURED, b.status)
        assertEquals(LoanStatus.OVERDUE, balance(rs(30_000), "2026-12-17", "2027-04-18", "4", type = LoanType.FIXED_TERM, maturity = "2027-04-17").status)
    }

    @Test fun `maturity date four months after 17 December`() =
        assertEquals(d("2027-04-17"), LoanMaturityCalculator.maturityAfterMonths(d("2026-12-17"), 4))

    @Test fun `maturity after months clamps to month end`() {
        assertEquals(d("2027-02-28"), LoanMaturityCalculator.maturityAfterMonths(d("2026-11-30"), 3))
        assertEquals(d("2028-02-29"), LoanMaturityCalculator.maturityAfterMonths(d("2027-11-30"), 3))
    }

    // ---- Example B: open-ended
    @Test fun `open ended loan keeps accruing for years and stays active`() {
        val a = balance(rs(10_000), "2026-12-17", "2027-01-17", "4")
        assertEquals(40_000L, a.totalInterest.amountInPaise)
        val later = balance(rs(10_000), "2026-12-17", "2028-12-17", "4")
        assertEquals(960_000L, later.totalInterest.amountInPaise) // 24 months x 400
        assertEquals(LoanStatus.ACTIVE, later.status)
        assertNull(later.maturityDate)
        assertEquals(0L, later.amountOverdue.amountInPaise)
    }

    // ---- settlement
    @Test fun `full repayment on the maturity date settles the loan`() {
        val full = Fx.repayment("r1", "2027-04-01", interestPaise = 360_000, principalPaise = rs(30_000))
        val b = amit("2027-04-01", repayments = listOf(full))
        assertEquals(LoanStatus.SETTLED, b.status)
        assertEquals(0L, b.totalOutstanding.amountInPaise)
        assertTrue(LoanSettlementCalculator.isSettled(b))
        assertEquals(rs(30_000) + 360_000L, b.totalRepayments.amountInPaise)
    }

    @Test fun `a settled loan stays at zero afterwards`() {
        val full = Fx.repayment("r1", "2027-04-01", 360_000, rs(30_000))
        val b = amit("2027-07-01", repayments = listOf(full))
        assertEquals(LoanStatus.SETTLED, b.status)
        assertEquals(0L, b.totalOutstanding.amountInPaise)
    }

    @Test fun `before the settling repayment the historical balance shows the loan unsettled`() {
        val full = Fx.repayment("r1", "2027-04-01", 360_000, rs(30_000))
        val before = amit("2027-03-01", repayments = listOf(full))
        assertEquals(LoanStatus.ACTIVE, before.status)
        assertEquals(rs(30_000), before.outstandingPrincipal.amountInPaise)
    }

    @Test fun `settlement amount is exactly the total outstanding and its split is all interest plus all principal`() {
        val b = amit("2027-04-01")
        assertEquals(b.totalOutstanding, LoanSettlementCalculator.settlementAmount(b))
        val split = LoanSettlementCalculator.settlementSplit(b)
        assertEquals(360_000L, split.interest.amountInPaise)
        assertEquals(rs(30_000), split.principal.amountInPaise)
        assertEquals(b.totalOutstanding, split.total)
    }

    @Test fun `maturity on a loan with a partial repayment stays matured then overdue while anything is unpaid`() {
        val partial = Fx.repayment("r1", "2027-04-01", 360_000, rs(10_000))
        assertEquals(LoanStatus.MATURED, amit("2027-04-01", repayments = listOf(partial)).status)
        assertEquals(LoanStatus.OVERDUE, amit("2027-04-02", repayments = listOf(partial)).status)
    }

    // ---- draft / cancelled
    @Test fun `draft loans accrue nothing`() {
        val b = balance(rs(10_000), "2027-01-01", "2027-06-01", "4", status = LoanStatus.DRAFT)
        assertEquals(LoanStatus.DRAFT, b.status)
        assertEquals(0L, b.totalInterest.amountInPaise)
        assertEquals(rs(10_000), b.totalOutstanding.amountInPaise)
    }

    @Test fun `cancelled loans owe nothing`() {
        val b = balance(rs(10_000), "2027-01-01", "2027-06-01", "4", status = LoanStatus.CANCELLED)
        assertEquals(LoanStatus.CANCELLED, b.status)
        assertEquals(0L, b.totalOutstanding.amountInPaise)
    }

    // ---- dates
    @Test fun `valuing a loan before it was lent is rejected`() {
        val cfg = Fx.config("4", "2027-01-01")
        val snap = Fx.snapshot(Fx.loan(rs(1_000), "2027-01-01"), cfg)
        val r = LoanBalanceCalculator.calculate(snap, d("2026-12-31"))
        assertTrue(r is DomainResult.Failure && r.error is DomainError.DateBeforeLendingDate)
    }

    @Test fun `future calculation dates work because the engine never reads a clock`() {
        val b = balance(rs(10_000), "2027-01-01", "2057-01-01", "4")
        assertEquals(360L * 40_000, b.totalInterest.amountInPaise) // 30 years x 12 months x ₹400
        assertEquals(rs(10_000) + 360L * 40_000, b.totalOutstanding.amountInPaise)
    }

    @Test fun `balance as of the lending date is just the principal`() {
        val b = balance(rs(10_000), "2027-01-01", "2027-01-01", "4")
        assertEquals(rs(10_000), b.totalOutstanding.amountInPaise)
        assertEquals(0L, b.totalInterest.amountInPaise)
    }

    @Test fun `balance fields reconcile`() {
        val b = amit("2027-04-15", overdue = "6")
        assertEquals(b.accruedInterest + b.capitalizedInterest, b.totalInterest)
        assertEquals(b.outstandingPrincipal + b.totalInterest, b.totalOutstanding)
        assertEquals(d("2027-04-15"), b.asOfDate)
        assertEquals(d("2027-04-15"), b.lastAccrualDate)
        assertEquals(d("2027-04-01"), b.maturityDate)
        assertEquals(rs(30_000), b.principal.amountInPaise)
    }
}
