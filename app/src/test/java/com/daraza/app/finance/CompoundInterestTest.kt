package com.daraza.app.finance

import com.daraza.app.domain.model.CompoundingFrequency.ANNIVERSARY
import com.daraza.app.domain.model.CompoundingFrequency.DAILY
import com.daraza.app.domain.model.CompoundingFrequency.HALF_YEARLY
import com.daraza.app.domain.model.CompoundingFrequency.MONTHLY
import com.daraza.app.domain.model.CompoundingFrequency.QUARTERLY
import com.daraza.app.domain.model.CompoundingFrequency.WEEKLY
import com.daraza.app.domain.model.CompoundingFrequency.YEARLY
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.DayCountConvention
import com.daraza.app.domain.model.DayCountConvention.ACTUAL_365
import com.daraza.app.domain.model.DayCountConvention.THIRTY_360
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.InterestRatePeriod.CUSTOM
import com.daraza.app.domain.model.InterestRatePeriod.HALF_YEARLY as HALF_YEARLY_RATE
import com.daraza.app.domain.model.InterestRatePeriod.QUARTERLY as QUARTERLY_RATE
import com.daraza.app.domain.model.LoanBalance
import com.daraza.app.finance.Fx.balance
import com.daraza.app.finance.Fx.d
import com.daraza.app.finance.Fx.rs
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Compound interest, exact paise, expected values from the independent exact oracle.
 * Rate period (how the rate is QUOTED) and compounding frequency (when interest is CAPITALISED) are independent settings.
 */
class CompoundInterestTest {
    private val p = rs(10_000) // 1,000,000 paise

    private fun b(
        asOf: String, rate: String, period: InterestRatePeriod = InterestRatePeriod.MONTHLY, comp: CompoundingFrequency,
        lending: String = "2027-01-01", conv: DayCountConvention = com.daraza.app.domain.model.InterestConfiguration.defaultDayCountFor(period),
        custom: Int? = null, principal: Long = p,
    ): LoanBalance = balance(principal, lending, asOf, rate, period, comp, conv, custom)

    private fun assertInterest(expectedCapitalized: Long, expectedAccrued: Long, actual: LoanBalance) {
        assertEquals("capitalized", expectedCapitalized, actual.capitalizedInterest.amountInPaise)
        assertEquals("accrued", expectedAccrued, actual.accruedInterest.amountInPaise)
        assertEquals("total", expectedCapitalized + expectedAccrued, actual.totalInterest.amountInPaise)
    }

    // ---- B. 3% a month, ₹10,000: A = P(1 + r)^n
    @Test fun `monthly compounding one period`() = assertInterest(30_000, 0, b("2027-02-01", "3", comp = MONTHLY))
    @Test fun `monthly compounding three periods is 1_03 cubed`() = assertInterest(92_727, 0, b("2027-04-01", "3", comp = MONTHLY)) // 10,927.27
    @Test fun `monthly compounding with a partial month`() = assertInterest(60_900, 15_914, b("2027-03-16", "3", comp = MONTHLY)) // 2 periods + 15 days on 10,609
    @Test fun `quarterly compounding two periods is 1_09 squared`() = assertInterest(188_100, 0, b("2027-07-01", "3", comp = QUARTERLY))
    @Test fun `quarterly compounding with a partial quarter`() = assertInterest(90_000, 49_050, b("2027-05-16", "3", comp = QUARTERLY))
    @Test fun `half yearly compounding for a year`() = assertInterest(392_400, 0, b("2028-01-01", "3", comp = HALF_YEARLY)) // 1.18^2
    @Test fun `yearly compounding for a year equals simple interest`() = assertInterest(360_000, 0, b("2028-01-01", "3", comp = YEARLY))
    @Test fun `anniversary compounding with a partial year`() = assertInterest(360_000, 244_800, b("2028-07-01", "3", comp = ANNIVERSARY))

    // ---- scenario 4: Karan, ₹20,000 at 3% monthly, compounded on the lending anniversary
    @Test fun `Karan the day before the first anniversary nothing is capitalised yet`() =
        assertInterest(0, 718_000, b("2027-12-31", "3", comp = ANNIVERSARY, principal = rs(20_000))) // 359 of 360 days
    @Test fun `Karan on the anniversary interest is capitalised`() =
        assertInterest(720_000, 0, b("2028-01-01", "3", comp = ANNIVERSARY, principal = rs(20_000)))   // 36% of 20,000
    @Test fun `Karan the day after the anniversary partial period accrues on the compounded base`() {
        val bal = b("2028-01-02", "3", comp = ANNIVERSARY, principal = rs(20_000))
        assertInterest(720_000, 2_720, bal) // 27,200 x 0.36 / 360
        assertEquals(d("2029-01-01"), bal.nextCompoundingDate)
    }
    @Test fun `Karan two years is 1_36 squared`() = assertInterest(1_699_200, 0, b("2029-01-01", "3", comp = ANNIVERSARY, principal = rs(20_000)))

    // ---- user-specified combinations of rate period and compounding frequency
    @Test fun `12 percent per quarter compounded quarterly for two quarters`() =
        assertInterest(254_400, 0, b("2027-07-01", "12", QUARTERLY_RATE, QUARTERLY)) // 1.12^2
    @Test fun `12 percent per quarter compounded quarterly with a partial quarter`() =
        assertInterest(120_000, 67_200, b("2027-05-16", "12", QUARTERLY_RATE, QUARTERLY))
    @Test fun `12 percent per quarter compounded quarterly is exactly 12 percent a period even on actual 365`() =
        assertInterest(254_400, 0, b("2027-07-01", "12", QUARTERLY_RATE, QUARTERLY, conv = ACTUAL_365))
    @Test fun `24 percent per six months compounded yearly for a year is 48 percent`() =
        assertInterest(480_000, 0, b("2028-01-01", "24", HALF_YEARLY_RATE, YEARLY))
    @Test fun `24 percent per six months compounded yearly for a year and a half`() =
        assertInterest(480_000, 355_200, b("2028-07-01", "24", HALF_YEARLY_RATE, YEARLY)) // 14,800 x 24%
    @Test fun `2 percent per week compounded monthly on actual 365`() {
        assertInterest(86_905, 0, b("2027-02-01", "2", InterestRatePeriod.WEEKLY, MONTHLY))   // annual 104.2857%, /12 = 8.69047619%
        assertInterest(181_362, 0, b("2027-03-01", "2", InterestRatePeriod.WEEKLY, MONTHLY))
        assertInterest(86_905, 43_476, b("2027-02-15", "2", InterestRatePeriod.WEEKLY, MONTHLY))
    }
    @Test fun `2 percent per week compounded monthly on 30 360 is exactly 30 over 7 percent a month`() =
        assertInterest(85_714, 0, b("2027-02-01", "2", InterestRatePeriod.WEEKLY, MONTHLY, conv = THIRTY_360))
    @Test fun `2 percent per week compounded weekly`() {
        assertInterest(61_208, 0, b("2027-01-22", "2", InterestRatePeriod.WEEKLY, WEEKLY))      // 1.02^3
        assertInterest(61_208, 9_096, b("2027-01-25", "2", InterestRatePeriod.WEEKLY, WEEKLY))  // + 3 days on 10,612.08
    }
    @Test fun `weekly rate with no compounding is simple`() =
        assertInterest(0, 20_000, b("2027-01-15", "1", InterestRatePeriod.WEEKLY, CompoundingFrequency.NONE))
    @Test fun `daily rate compounded daily`() = assertInterest(10_045, 0, b("2027-01-11", "0.1", InterestRatePeriod.DAILY, DAILY)) // 1.001^10
    @Test fun `custom period 5 percent per 10 days compounded monthly`() =
        assertInterest(152_083, 0, b("2027-02-01", "5", CUSTOM, MONTHLY, custom = 10))
    @Test fun `custom period 3 percent per 10 days compounded weekly`() =
        assertInterest(42_441, 0, b("2027-01-15", "3", CUSTOM, WEEKLY, custom = 10))

    // ---- calendar edge cases
    @Test fun `lent on the 31st monthly compounding February is a complete period`() {
        assertInterest(30_000, 0, b("2027-02-28", "3", comp = MONTHLY, lending = "2027-01-31"))
        assertInterest(60_900, 0, b("2027-03-31", "3", comp = MONTHLY, lending = "2027-01-31"))
        assertInterest(30_000, 0, b("2028-02-29", "3", comp = MONTHLY, lending = "2028-01-31")) // leap year
    }
    @Test fun `leap day anniversary falls on 28 February in a normal year`() {
        assertInterest(360_000, 0, b("2029-02-28", "3", comp = ANNIVERSARY, lending = "2028-02-29"))
        assertInterest(0, 358_000, b("2029-02-27", "3", comp = ANNIVERSARY, lending = "2028-02-29"))
        assertInterest(2_421_020, 0, b("2032-02-29", "3", comp = ANNIVERSARY, lending = "2028-02-29")) // four anniversaries
    }
    @Test fun `quarterly compounding lent on 30 November`() =
        assertInterest(90_000, 0, b("2027-02-28", "3", comp = QUARTERLY, lending = "2026-11-30"))

    // ---- invariants
    @Test fun `yearly compounding equals simple interest within the first year`() {
        val simple = balance(p, "2027-01-01", "2027-12-31", "3", InterestRatePeriod.MONTHLY).totalInterest.amountInPaise
        val yearly = b("2027-12-31", "3", comp = YEARLY).totalInterest.amountInPaise
        assertEquals(simple, yearly)
    }
    @Test fun `compounding never reduces interest compared with simple`() {
        val simple = balance(p, "2027-01-01", "2028-01-01", "3").totalInterest.amountInPaise
        for (f in listOf(DAILY, WEEKLY, MONTHLY, QUARTERLY, HALF_YEARLY)) {
            val c = b("2028-01-01", "3", comp = f).totalInterest.amountInPaise
            assertEquals("$f must not be below simple", true, c >= simple)
        }
    }
    @Test fun `more frequent compounding gives at least as much interest`() {
        val results = listOf(YEARLY, HALF_YEARLY, QUARTERLY, MONTHLY).map { b("2029-01-01", "3", comp = it).totalInterest.amountInPaise }
        assertEquals(results.sorted(), results)
    }
    @Test fun `capitalized and accrued interest are reported separately and add to total`() {
        val bal = b("2027-03-16", "3", comp = MONTHLY)
        assertEquals(bal.capitalizedInterest + bal.accruedInterest, bal.totalInterest)
        assertEquals(bal.outstandingPrincipal + bal.totalInterest, bal.totalOutstanding)
    }
    @Test fun `next compounding date is reported`() {
        assertEquals(d("2027-03-01"), b("2027-02-10", "3", comp = MONTHLY).nextCompoundingDate)
        assertEquals(null, balance(p, "2027-01-01", "2027-02-10", "3").nextCompoundingDate)
    }
}
