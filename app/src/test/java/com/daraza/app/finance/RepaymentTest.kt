package com.daraza.app.finance

import com.daraza.app.domain.error.DomainError
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.error.errorOrNull
import com.daraza.app.domain.error.getOrThrow
import com.daraza.app.domain.finance.LoanBalanceCalculator
import com.daraza.app.domain.finance.LoanOperations
import com.daraza.app.domain.finance.LoanSnapshot
import com.daraza.app.domain.finance.RepaymentAllocator
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.Loan
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.NewRepayment
import com.daraza.app.domain.model.PaymentMethod
import com.daraza.app.domain.model.RepaymentAllocation
import com.daraza.app.domain.model.RepaymentAllocation.INTEREST_FIRST
import com.daraza.app.domain.model.RepaymentAllocation.PRINCIPAL_FIRST
import com.daraza.app.domain.model.RepaymentAllocation.PROPORTIONAL
import com.daraza.app.finance.Fx.d
import com.daraza.app.finance.Fx.rs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RepaymentTest {

    // ================= allocator (pure)
    private fun split(policy: RepaymentAllocation, amount: Long, interest: Long, principal: Long) =
        RepaymentAllocator.allocate(policy, Money(amount), Money(interest), Money(principal)).getOrThrow()

    @Test fun `scenario 3 Priya interest first 2000 against 400 interest and 10000 principal`() {
        val s = split(INTEREST_FIRST, rs(2_000), rs(400), rs(10_000))
        assertEquals(rs(400), s.interest.amountInPaise)
        assertEquals(rs(1_600), s.principal.amountInPaise)
        assertEquals(rs(2_000), s.total.amountInPaise)
    }

    @Test fun `interest first with a repayment smaller than the interest`() {
        val s = split(INTEREST_FIRST, rs(100), rs(400), rs(10_000))
        assertEquals(rs(100), s.interest.amountInPaise)
        assertEquals(0L, s.principal.amountInPaise)
    }

    @Test fun `principal first`() {
        val s = split(PRINCIPAL_FIRST, rs(3_000), rs(400), rs(10_000))
        assertEquals(0L, s.interest.amountInPaise)
        assertEquals(rs(3_000), s.principal.amountInPaise)
    }

    @Test fun `principal first spills into interest once principal is cleared`() {
        val s = split(PRINCIPAL_FIRST, rs(10_200), rs(400), rs(10_000))
        assertEquals(rs(200), s.interest.amountInPaise)
        assertEquals(rs(10_000), s.principal.amountInPaise)
    }

    @Test fun `proportional split 2000 against 400 interest and 10000 principal`() {
        val s = split(PROPORTIONAL, rs(2_000), rs(400), rs(10_000))
        assertEquals(7_692L, s.interest.amountInPaise)      // 200,000 x 40,000 / 1,040,000 = 7,692.3 paise
        assertEquals(192_308L, s.principal.amountInPaise)
        assertEquals(rs(2_000), s.total.amountInPaise)
    }

    @Test fun `proportional rounds half up at the single rounding boundary`() {
        // 1 x 1 / 2 = 0.5 paise of interest -> rounds up to 1
        val s = split(PROPORTIONAL, 1, 1, 1)
        assertEquals(1L, s.interest.amountInPaise)
        assertEquals(0L, s.principal.amountInPaise)
    }

    @Test fun `every policy agrees on a full payoff`() {
        for (policy in RepaymentAllocation.entries) {
            val s = split(policy, rs(10_400), rs(400), rs(10_000))
            assertEquals("$policy interest", rs(400), s.interest.amountInPaise)
            assertEquals("$policy principal", rs(10_000), s.principal.amountInPaise)
        }
    }

    @Test fun `allocations always sum exactly to the amount and stay within bounds`() {
        val amounts = listOf(1L, 7L, 333L, 12_345L, 99_999L, 1_040_000L)
        for (policy in RepaymentAllocation.entries) for (a in amounts) {
            val s = split(policy, a, 40_000, 1_000_000)
            assertEquals(a, s.total.amountInPaise)
            assertTrue(s.interest.amountInPaise in 0..40_000)
            assertTrue(s.principal.amountInPaise in 0..1_000_000)
        }
    }

    @Test fun `non positive repayments are rejected`() {
        for (amount in listOf(0L, -1L, -rs(500))) {
            val e = RepaymentAllocator.allocate(INTEREST_FIRST, Money(amount), Money(100), Money(1_000)).errorOrNull()
            assertTrue(e is DomainError.InvalidRepaymentAmount)
        }
    }

    @Test fun `overpayment is rejected`() {
        val e = RepaymentAllocator.allocate(INTEREST_FIRST, Money(1_101), Money(100), Money(1_000)).errorOrNull()
        assertEquals(DomainError.RepaymentExceedsBalance(1_101, 1_100), e)
    }

    // ================= replaying history with permanent allocations
    private fun priya(asOf: String, vararg r: com.daraza.app.domain.model.Repayment) =
        Fx.balance(rs(10_000), "2027-01-01", asOf, "4", repayments = r.toList())

    @Test fun `Priya after the repayment principal is 8400 and interest is zero`() {
        val b = priya("2027-02-01", Fx.repayment("r1", "2027-02-01", interestPaise = rs(400), principalPaise = rs(1_600)))
        assertEquals(rs(8_400), b.outstandingPrincipal.amountInPaise)
        assertEquals(0L, b.totalInterest.amountInPaise)
        assertEquals(rs(400), b.interestPaid.amountInPaise)
        assertEquals(rs(2_000), b.totalRepayments.amountInPaise)
    }

    @Test fun `Priya next month interest accrues on the reduced principal`() {
        val b = priya("2027-03-01", Fx.repayment("r1", "2027-02-01", rs(400), rs(1_600)))
        assertEquals(33_600L, b.totalInterest.amountInPaise) // 4% of 8,400
        assertEquals(rs(8_400) + 33_600L, b.totalOutstanding.amountInPaise)
    }

    @Test fun `principal first repayment leaves the interest outstanding`() {
        val r = Fx.repayment("r1", "2027-02-01", interestPaise = 0, principalPaise = rs(3_000))
        val b1 = priya("2027-02-01", r)
        assertEquals(rs(7_000), b1.outstandingPrincipal.amountInPaise)
        assertEquals(40_000L, b1.totalInterest.amountInPaise)
        assertEquals(68_000L, priya("2027-03-01", r).totalInterest.amountInPaise) // 400 + 4% of 7,000
    }

    @Test fun `multiple repayments`() {
        val r1 = Fx.repayment("r1", "2027-02-01", 40_000, 60_000, seq = 1)
        val r2 = Fx.repayment("r2", "2027-03-01", 37_600, 162_400, seq = 2)
        assertEquals(37_600L, priya("2027-03-01", r1).totalInterest.amountInPaise)
        val after = priya("2027-03-01", r1, r2)
        assertEquals(777_600L, after.outstandingPrincipal.amountInPaise)
        assertEquals(0L, after.totalInterest.amountInPaise)
        assertEquals(15_552L, priya("2027-03-16", r1, r2).totalInterest.amountInPaise)
        assertEquals(rs(1_000) + rs(2_000), priya("2027-03-16", r1, r2).totalRepayments.amountInPaise)
    }

    @Test fun `two repayments on the same date are applied in recorded order`() {
        val a = Fx.repayment("a", "2027-02-01", 20_000, 0, seq = 1)
        val b = Fx.repayment("b", "2027-02-01", 20_000, 80_000, seq = 2)
        val bal = priya("2027-02-01", a, b)
        assertEquals(920_000L, bal.outstandingPrincipal.amountInPaise)
        assertEquals(0L, bal.totalInterest.amountInPaise)
    }

    @Test fun `a repayment on the lending date itself is valid`() {
        val bal = priya("2027-01-01", Fx.repayment("r1", "2027-01-01", 0, 10_000))
        assertEquals(990_000L, bal.outstandingPrincipal.amountInPaise)
    }

    @Test fun `repayment on the maturity date then overdue interest runs only on what is left`() {
        val r = Fx.repayment("r1", "2027-04-01", interestPaise = 360_000, principalPaise = 1_000_000)
        val b = Fx.balance(rs(30_000), "2027-01-01", "2027-04-15", "4", type = LoanType.FIXED_TERM, maturity = "2027-04-01", overdue = "6", repayments = listOf(r))
        assertEquals(2_000_000L, b.outstandingPrincipal.amountInPaise)
        assertEquals(56_000L, b.totalInterest.amountInPaise) // 14 days at 6% a month on 20,000
        assertEquals(LoanStatus.OVERDUE, b.status)
    }

    @Test fun `historical balance ignores repayments dated after the as of date`() {
        val r = Fx.repayment("r1", "2027-03-01", 80_000, 120_000)
        val earlier = priya("2027-02-01", r)
        assertEquals(rs(10_000), earlier.outstandingPrincipal.amountInPaise)
        assertEquals(40_000L, earlier.totalInterest.amountInPaise)
        assertEquals(0L, earlier.totalRepayments.amountInPaise)
    }

    @Test fun `reversed repayments are excluded from every balance`() {
        val r = Fx.repayment("r1", "2027-02-01", 40_000, 160_000, reversedAtSeq = 9)
        val b = priya("2027-03-01", r)
        assertEquals(rs(10_000), b.outstandingPrincipal.amountInPaise)
        assertEquals(80_000L, b.totalInterest.amountInPaise)
        assertEquals(0L, b.totalRepayments.amountInPaise)
    }

    @Test fun `compound loan repayment pays capitalized interest before accrued`() {
        // 3% monthly compounded monthly; repay only ₹100 of the ₹300 interest on the first compounding date
        val r = Fx.repayment("r1", "2027-02-01", interestPaise = 10_000, principalPaise = 0)
        val b1 = Fx.balance(rs(10_000), "2027-01-01", "2027-02-01", "3", comp = CompoundingFrequency.MONTHLY, repayments = listOf(r))
        assertEquals(20_000L, b1.capitalizedInterest.amountInPaise)
        assertEquals(0L, b1.accruedInterest.amountInPaise)
        // next month's interest compounds on principal + the 200 still capitalised
        val b2 = Fx.balance(rs(10_000), "2027-01-01", "2027-03-01", "3", comp = CompoundingFrequency.MONTHLY, repayments = listOf(r))
        assertEquals(50_600L, b2.totalInterest.amountInPaise)
    }

    @Test fun `compound loan repayment with principal`() {
        val r = Fx.repayment("r1", "2027-02-01", 30_000, 70_000)
        val b = Fx.balance(rs(10_000), "2027-01-01", "2027-04-01", "3", comp = CompoundingFrequency.MONTHLY, repayments = listOf(r))
        assertEquals(930_000L, b.outstandingPrincipal.amountInPaise)
        assertEquals(56_637L, b.totalInterest.amountInPaise) // 9,300 x (1.03^2 - 1)
    }

    @Test fun `compound loan repayment in the middle of a compounding period`() {
        val r = Fx.repayment("r1", "2027-01-16", 15_000, 35_000)
        assertEquals(14_475L, Fx.balance(rs(10_000), "2027-01-01", "2027-02-01", "3", comp = CompoundingFrequency.MONTHLY, repayments = listOf(r)).totalInterest.amountInPaise)
        assertEquals(43_859L, Fx.balance(rs(10_000), "2027-01-01", "2027-03-01", "3", comp = CompoundingFrequency.MONTHLY, repayments = listOf(r)).totalInterest.amountInPaise)
    }

    @Test fun `an inconsistent stored allocation is reported not hidden`() {
        val bad = Fx.repayment("r1", "2027-02-01", interestPaise = 999_999, principalPaise = 0)
        val cfg = Fx.config("4", "2027-01-01")
        val r = LoanBalanceCalculator.calculate(Fx.snapshot(Fx.loan(rs(10_000), "2027-01-01"), cfg, repayments = listOf(bad)), d("2027-03-01"))
        assertTrue(r is DomainResult.Failure && r.error is DomainError.InconsistentHistory)
    }

    // ================= LoanOperations: end-to-end allocation, rules, ordering, reversal
    private val today = d("2027-12-31")
    private fun snap(alloc: RepaymentAllocation = INTEREST_FIRST, status: LoanStatus = LoanStatus.ACTIVE, comp: CompoundingFrequency = CompoundingFrequency.NONE,
                     repayments: List<com.daraza.app.domain.model.Repayment> = emptyList(), principal: Long = rs(10_000)): LoanSnapshot {
        val cfg = Fx.config("4", "2027-01-01", allocation = alloc, comp = comp)
        return Fx.snapshot(Fx.loan(principal, "2027-01-01", status = status), cfg, repayments = repayments)
    }
    private fun req(amount: Long, date: String) = NewRepayment(Fx.LOAN_ID, Money(amount), d(date), PaymentMethod.UPI, " UTR1 ", " note ")
    private fun prepare(s: LoanSnapshot, r: NewRepayment, id: String = "new", seq: Long = 100) =
        LoanOperations.prepareRepayment(s, r, id, Fx.T0.plusSeconds(seq), today)

    @Test fun `operations allocate interest first by default and record the permanent split`() {
        val p = prepare(snap(), req(rs(2_000), "2027-02-01")).getOrThrow()
        assertEquals(rs(400), p.repayment.allocationToInterest.amountInPaise)
        assertEquals(rs(1_600), p.repayment.allocationToPrincipal.amountInPaise)
        assertEquals(rs(8_400), p.balanceAfter.outstandingPrincipal.amountInPaise)
        assertEquals(0L, p.balanceAfter.totalInterest.amountInPaise)
        assertEquals(40_000L, p.eventResult.interestGenerated)
        assertEquals("UTR1", p.repayment.reference)
        assertEquals("note", p.repayment.notes)
        assertFalse(p.settlesLoan)
    }

    @Test fun `operations honour the configured allocation policy`() {
        val pf = prepare(snap(PRINCIPAL_FIRST), req(rs(3_000), "2027-02-01")).getOrThrow()
        assertEquals(0L, pf.repayment.allocationToInterest.amountInPaise)
        assertEquals(rs(3_000), pf.repayment.allocationToPrincipal.amountInPaise)
        val pr = prepare(snap(PROPORTIONAL), req(rs(2_000), "2027-02-01")).getOrThrow()
        assertEquals(7_692L, pr.repayment.allocationToInterest.amountInPaise)
    }

    @Test fun `a later configuration change does not rewrite an already recorded allocation`() {
        val first = prepare(snap(), req(rs(2_000), "2027-02-01"), "r1", 1).getOrThrow().repayment
        // switch to principal-first afterwards: stored split is untouched and replays identically
        val cfg2 = Fx.config("4", "2027-01-01", allocation = PRINCIPAL_FIRST)
        val s = Fx.snapshot(Fx.loan(rs(10_000), "2027-01-01"), cfg2, repayments = listOf(first))
        val b = LoanBalanceCalculator.calculate(s, d("2027-02-01")).getOrThrow()
        assertEquals(rs(8_400), b.outstandingPrincipal.amountInPaise)
        assertEquals(rs(400), b.interestPaid.amountInPaise)
    }

    @Test fun `full payoff settles the loan`() {
        val p = prepare(snap(), req(rs(10_400), "2027-02-01")).getOrThrow()
        assertTrue(p.settlesLoan)
        assertEquals(0L, p.balanceAfter.totalOutstanding.amountInPaise)
        assertEquals(LoanStatus.SETTLED, p.balanceAfter.status)
    }

    @Test fun `overpayment is rejected by operations`() {
        val e = prepare(snap(), req(rs(10_401), "2027-02-01")).errorOrNull()
        assertTrue(e is DomainError.RepaymentExceedsBalance)
    }

    @Test fun `zero and negative amounts are rejected`() {
        assertTrue(prepare(snap(), req(0, "2027-02-01")).errorOrNull() is DomainError.InvalidRepaymentAmount)
        assertTrue(prepare(snap(), req(-5, "2027-02-01")).errorOrNull() is DomainError.InvalidRepaymentAmount)
    }

    @Test fun `repayment before the lending date is rejected`() =
        assertTrue(prepare(snap(), req(100, "2026-12-31")).errorOrNull() is DomainError.DateBeforeLendingDate)

    @Test fun `repayment in the future is rejected`() =
        assertTrue(prepare(snap(), req(100, "2028-01-01")).errorOrNull() is DomainError.DateInFuture)

    @Test fun `settled draft and cancelled loans reject repayments`() {
        assertTrue(prepare(snap(status = LoanStatus.SETTLED), req(100, "2027-02-01")).errorOrNull() is DomainError.LoanAlreadySettled)
        assertTrue(prepare(snap(status = LoanStatus.DRAFT), req(100, "2027-02-01")).errorOrNull() is DomainError.LoanNotActive)
        assertTrue(prepare(snap(status = LoanStatus.CANCELLED), req(100, "2027-02-01")).errorOrNull() is DomainError.LoanNotActive)
    }

    @Test fun `wrong currency is rejected`() {
        val e = prepare(snap(), NewRepayment(Fx.LOAN_ID, Money(100, "USD"), d("2027-02-01"))).errorOrNull()
        assertTrue(e is DomainError.CurrencyMismatch)
    }

    @Test fun `an entry dated before the latest entry is rejected but the same date is allowed`() {
        val later = Fx.repayment("r1", "2027-03-01", 80_000, 20_000, seq = 1)
        val s = snap(repayments = listOf(later))
        assertTrue(prepare(s, req(100, "2027-02-15")).errorOrNull() is DomainError.OutOfOrderEntry)
        assertTrue(prepare(s, req(100, "2027-03-01")).getOrNull0() != null)
    }

    @Test fun `historical repayment can be entered when it is not before an existing one`() {
        val p = prepare(snap(), req(rs(1_000), "2027-01-20")).getOrThrow() // 19 days of interest, entered long after
        assertEquals(25_333L, p.repayment.allocationToInterest.amountInPaise) // 1,000,000 x .48 x 19/360 = 25,333.33
        assertEquals(rs(1_000) - 25_333L, p.repayment.allocationToPrincipal.amountInPaise)
    }

    @Test fun `repayment recorded on the maturity date`() {
        val cfg = Fx.config("4", "2027-01-01")
        val loan = Fx.loan(rs(30_000), "2027-01-01", LoanType.FIXED_TERM, "2027-04-01")
        val p = LoanOperations.prepareRepayment(Fx.snapshot(loan, cfg), req(rs(3_600), "2027-04-01"), "r", Fx.T0.plusSeconds(1), today).getOrThrow()
        assertEquals(360_000L, p.repayment.allocationToInterest.amountInPaise)
        assertEquals(0L, p.repayment.allocationToPrincipal.amountInPaise)
        assertEquals(LoanStatus.MATURED, p.balanceAfter.status)
    }

    // ---- reversal rules
    @Test fun `only the most recent entry can be reversed`() {
        val r1 = Fx.repayment("r1", "2027-02-01", 40_000, 60_000, seq = 1)
        val r2 = Fx.repayment("r2", "2027-03-01", 37_600, 62_400, seq = 2)
        val s = snap(repayments = listOf(r1, r2))
        assertTrue(LoanOperations.checkReversible(s, "r1") is DomainError.ReversalNotAllowed)
        assertEquals(null, LoanOperations.checkReversible(s, "r2"))
    }

    @Test fun `a reversed entry cannot be reversed again`() {
        val r = Fx.repayment("r1", "2027-02-01", 40_000, 60_000, seq = 1, reversedAtSeq = 2)
        assertTrue(LoanOperations.checkReversible(snap(repayments = listOf(r)), "r1") is DomainError.ReversalNotAllowed)
    }

    @Test fun `after reversing the latest entry a replacement can be recorded for the same date`() {
        val r1 = Fx.repayment("r1", "2027-02-01", 40_000, 60_000, seq = 1, reversedAtSeq = 5)
        val replacement = prepare(snap(repayments = listOf(r1)), req(rs(2_000), "2027-02-01"), "r2", 10).getOrThrow()
        assertEquals(rs(8_400), replacement.balanceAfter.outstandingPrincipal.amountInPaise)
    }

    // ---- interest adjustments (the only sanctioned way to change historical interest)
    private fun adjust(s: LoanSnapshot, amount: Long, date: String, reason: String = "goodwill", id: String = "adj", seq: Long = 50) =
        LoanOperations.prepareAdjustment(s, id, Money(amount), d(date), reason, Fx.T0.plusSeconds(seq), today)

    @Test fun `a waiver reduces interest owed`() {
        val a = adjust(snap(), -10_000, "2027-02-01").getOrThrow()
        assertEquals(30_000L, a.balanceAfter.totalInterest.amountInPaise)
        assertEquals(40_000L, a.balanceBefore.totalInterest.amountInPaise)
        assertEquals(40_000L, a.eventResult.interestGenerated)
    }

    @Test fun `a positive adjustment adds interest owed`() =
        assertEquals(45_000L, adjust(snap(), 5_000, "2027-02-01").getOrThrow().balanceAfter.totalInterest.amountInPaise)

    @Test fun `waiving more than the interest owed is rejected`() =
        assertTrue(adjust(snap(), -40_001, "2027-02-01").errorOrNull() is DomainError.InvalidAdjustment)

    @Test fun `adjustments need a reason and a non zero amount`() {
        assertTrue(adjust(snap(), 100, "2027-02-01", reason = "  ").errorOrNull() is DomainError.InvalidAdjustment)
        assertTrue(adjust(snap(), 0, "2027-02-01").errorOrNull() is DomainError.InvalidAdjustment)
    }

    @Test fun `waiver then payoff settles an open ended loan manually`() {
        val adj = adjust(snap(), -40_000, "2027-02-01").getOrThrow().adjustment
        val s = snap().copy(adjustments = listOf(adj))
        val pay = prepare(s, req(rs(10_000), "2027-02-01"), "r1", 60).getOrThrow()
        assertTrue(pay.settlesLoan)
    }

    @Test fun `an adjustment is reversible only while it is the latest entry`() {
        val adj = Fx.adjustment("adj", "2027-02-01", -10_000, seq = 1)
        val r = Fx.repayment("r1", "2027-02-01", 30_000, 70_000, seq = 2)
        assertTrue(LoanOperations.checkReversible(snap().copy(adjustments = listOf(adj), repayments = listOf(r)), "adj") != null)
        assertEquals(null, LoanOperations.checkReversible(snap().copy(adjustments = listOf(adj)), "adj"))
    }

    // ---- reconstruction "as known at" an instant
    @Test fun `balance can be reconstructed as it was known at an earlier moment`() {
        val r = Fx.repayment("r1", "2027-02-01", 40_000, 160_000, seq = 10, reversedAtSeq = 30)
        val s = snap(repayments = listOf(r))
        val cfgNow = LoanBalanceCalculator.calculate(s, d("2027-03-01")).getOrThrow()                   // reversed: excluded
        val known20 = LoanBalanceCalculator.calculate(s, d("2027-03-01"), Fx.T0.plusSeconds(20)).getOrThrow() // before reversal: included
        val known5 = LoanBalanceCalculator.calculate(s, d("2027-03-01"), Fx.T0.plusSeconds(5)).getOrThrow()   // before it was recorded
        assertEquals(rs(10_000), cfgNow.outstandingPrincipal.amountInPaise)
        assertEquals(rs(8_400), known20.outstandingPrincipal.amountInPaise)
        assertEquals(rs(10_000), known5.outstandingPrincipal.amountInPaise)
    }

    private fun <T> DomainResult<T>.getOrNull0(): T? = (this as? DomainResult.Success)?.value
}
