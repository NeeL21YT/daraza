package com.daraza.app.finance

import com.daraza.app.domain.model.DayCountConvention.ACTUAL_360
import com.daraza.app.domain.model.DayCountConvention.ACTUAL_365
import com.daraza.app.domain.model.DayCountConvention.ACTUAL_ACTUAL
import com.daraza.app.domain.model.DayCountConvention.THIRTY_360
import com.daraza.app.domain.model.InterestRatePeriod.CUSTOM
import com.daraza.app.domain.model.InterestRatePeriod.DAILY
import com.daraza.app.domain.model.InterestRatePeriod.HALF_YEARLY
import com.daraza.app.domain.model.InterestRatePeriod.MONTHLY
import com.daraza.app.domain.model.InterestRatePeriod.QUARTERLY
import com.daraza.app.domain.model.InterestRatePeriod.WEEKLY
import com.daraza.app.domain.model.InterestRatePeriod.YEARLY
import com.daraza.app.finance.Fx.balance
import com.daraza.app.finance.Fx.rs
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Simple interest, exact paise. Principal is ₹10,000 = 1,000,000 paise unless stated.
 * Expected values were computed independently in exact rational arithmetic (Python Fraction) from the written formulas.
 */
class SimpleInterestTest {
    private val p = rs(10_000)
    private fun interest(asOf: String, rate: String, period: com.daraza.app.domain.model.InterestRatePeriod = MONTHLY, lending: String = "2027-01-01",
                         conv: com.daraza.app.domain.model.DayCountConvention = com.daraza.app.domain.model.InterestConfiguration.defaultDayCountFor(period),
                         custom: Int? = null, principal: Long = p): Long =
        balance(principal, lending, asOf, rate, period, conv = conv, custom = custom).totalInterest.amountInPaise

    // ---- A. ₹10,000 at 4% monthly
    @Test fun `one full month at 4 percent is 400 rupees`() = assertEquals(40_000L, interest("2027-02-01", "4"))
    @Test fun `half a month at 4 percent is 200 rupees`() = assertEquals(20_000L, interest("2027-01-16", "4"))
    @Test fun `three months at 4 percent is 1200 rupees`() = assertEquals(120_000L, interest("2027-04-01", "4"))
    @Test fun `zero elapsed days accrues nothing`() = assertEquals(0L, interest("2027-01-01", "4"))
    @Test fun `one day at 4 percent a month on 30 360 is 1 30th of 400 rupees`() = assertEquals(1_333L, interest("2027-01-02", "4")) // 13.333.. rupees
    @Test fun `scenario 1 Rahul 10000 at 2 percent monthly open ended for one month is exactly 200 rupees`() {
        val b = balance(p, "2027-01-01", "2027-02-01", "2")
        assertEquals(20_000L, b.totalInterest.amountInPaise)
        assertEquals(p + 20_000L, b.totalOutstanding.amountInPaise)
        assertEquals(0L, b.capitalizedInterest.amountInPaise)
    }

    // ---- the day-count convention is configurable, not hard-coded
    @Test fun `same 2 percent monthly loan under each convention for 31 days`() {
        assertEquals(20_000L, interest("2027-02-01", "2", conv = THIRTY_360))
        assertEquals(20_384L, interest("2027-02-01", "2", conv = ACTUAL_365))   // 1,000,000 x 0.24 x 31/365 = 20,383.56
        assertEquals(20_667L, interest("2027-02-01", "2", conv = ACTUAL_360))   // 1,000,000 x 0.24 x 31/360 = 20,666.67
        assertEquals(20_384L, interest("2027-02-01", "2", conv = ACTUAL_ACTUAL)) // all in 2027: 31/365
    }

    @Test fun `actual 365 monthly rate uses daily rate of monthly times 12 over 365`() {
        // 4% monthly = 0.48 a year; 10 days = 1,000,000 x 0.48 x 10/365 = 13,150.68
        assertEquals(13_151L, interest("2027-01-11", "4", conv = ACTUAL_365))
    }

    // ---- every rate period (exact paise)
    @Test fun `daily rate 0_1 percent for 10 days`() = assertEquals(10_000L, interest("2027-01-11", "0.1", DAILY))
    @Test fun `daily rate is the same under 30 360`() = assertEquals(10_000L, interest("2027-01-11", "0.1", DAILY, conv = THIRTY_360))
    @Test fun `weekly rate 1 percent for 14 days is exactly 2 percent`() = assertEquals(20_000L, interest("2027-01-15", "1", WEEKLY))
    @Test fun `weekly rate 1 percent for 10 days is a prorated 10 over 7 percent`() = assertEquals(14_286L, interest("2027-01-11", "1", WEEKLY)) // 14,285.71
    @Test fun `weekly rate 1 percent for 31 days`() = assertEquals(44_286L, interest("2027-02-01", "1", WEEKLY)) // 1,000,000 x 0.01 x 31/7 = 44,285.71
    @Test fun `weekly rate under 30 360 counts 30E days`() = assertEquals(14_286L, interest("2027-01-11", "1", WEEKLY, conv = THIRTY_360))
    @Test fun `monthly rate`() = assertEquals(40_000L, interest("2027-02-01", "4", MONTHLY))
    @Test fun `quarterly rate 12 percent for one quarter`() = assertEquals(120_000L, interest("2027-04-01", "12", QUARTERLY))
    @Test fun `quarterly rate 12 percent for 45 days`() = assertEquals(60_000L, interest("2027-02-16", "12", QUARTERLY))
    @Test fun `half yearly rate 24 percent for six months`() = assertEquals(240_000L, interest("2027-07-01", "24", HALF_YEARLY))
    @Test fun `half yearly rate 24 percent for one year is 48 percent`() = assertEquals(480_000L, interest("2028-01-01", "24", HALF_YEARLY))
    @Test fun `yearly rate 12 percent for one year`() = assertEquals(120_000L, interest("2028-01-01", "12", YEARLY))
    @Test fun `custom period 3 percent per 10 days for 25 days`() = assertEquals(75_000L, interest("2027-01-26", "3", CUSTOM, custom = 10))
    @Test fun `custom period 3 percent per 45 days for 90 days`() = assertEquals(60_000L, interest("2027-04-01", "3", CUSTOM, custom = 45))

    // ---- leap years
    @Test fun `yearly rate over a non leap year on actual 365 is exactly the rate`() = assertEquals(120_000L, interest("2028-01-01", "12", YEARLY, conv = ACTUAL_365))
    @Test fun `yearly rate over a leap year on actual 365 earns one extra day`() =
        assertEquals(120_329L, interest("2029-01-01", "12", YEARLY, lending = "2028-01-01", conv = ACTUAL_365)) // 366/365
    @Test fun `yearly rate over a leap year on actual actual is exactly the rate`() =
        assertEquals(120_000L, interest("2029-01-01", "12", YEARLY, lending = "2028-01-01", conv = ACTUAL_ACTUAL))
    @Test fun `actual actual spanning a leap year boundary`() =
        assertEquals(120_165L, interest("2028-07-01", "12", YEARLY, lending = "2027-07-01", conv = ACTUAL_ACTUAL)) // 184/365 + 182/366
    @Test fun `february in a leap year versus a normal year on actual 365`() {
        assertEquals(28_603L, interest("2028-03-01", "3", lending = "2028-02-01", conv = ACTUAL_365)) // 29 days
        assertEquals(27_616L, interest("2027-03-01", "3", lending = "2027-02-01", conv = ACTUAL_365)) // 28 days
    }
    @Test fun `february under 30 360 is always a full month`() {
        assertEquals(30_000L, interest("2028-03-01", "3", lending = "2028-02-01", conv = THIRTY_360))
        assertEquals(30_000L, interest("2027-03-01", "3", lending = "2027-02-01", conv = THIRTY_360))
    }
    @Test fun `actual actual daily rate shows the leap year length factor`() {
        // documented consequence: a daily rate on ACTUAL_ACTUAL is scaled 365/366 inside a leap year
        assertEquals(997L, interest("2029-01-01", "0.1", DAILY, lending = "2028-12-31", conv = ACTUAL_ACTUAL))
    }

    // ---- month-end lending dates on 30/360
    @Test fun `lent on the 31st counts as the 30th`() {
        assertEquals(28_000L, interest("2027-02-28", "3", lending = "2027-01-31"))
        assertEquals(60_000L, interest("2027-03-31", "3", lending = "2027-01-31"))
    }

    // ---- additivity: valuing at a date never depends on intermediate valuations
    @Test fun `actual 365 interest over two consecutive intervals adds up to the whole interval`() {
        val whole = interest("2027-03-01", "4", conv = ACTUAL_365)                                              // 59 days
        val first = interest("2027-02-01", "4", conv = ACTUAL_365)                                              // 31 days
        val second = balance(p, "2027-02-01", "2027-03-01", "4", conv = ACTUAL_365).totalInterest.amountInPaise // 28 days
        assertEquals(77_589L, whole)
        assertEquals(40_767L, first)
        assertEquals(36_822L, second)
        assertEquals(whole, first + second)
    }
}
