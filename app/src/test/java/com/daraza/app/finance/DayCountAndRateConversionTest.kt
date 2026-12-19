package com.daraza.app.finance

import com.daraza.app.domain.finance.CompoundingSchedule
import com.daraza.app.domain.finance.DayCountCalculator
import com.daraza.app.domain.finance.DayCountPart
import com.daraza.app.domain.finance.InterestRateConverter
import com.daraza.app.domain.model.CompoundingFrequency
import com.daraza.app.domain.model.DayCountConvention.ACTUAL_360
import com.daraza.app.domain.model.DayCountConvention.ACTUAL_365
import com.daraza.app.domain.model.DayCountConvention.ACTUAL_ACTUAL
import com.daraza.app.domain.model.DayCountConvention.THIRTY_360
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.finance.Fx.d
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DayCountAndRateConversionTest {

    // ---------- day counts
    @Test fun `actual days are end-exclusive`() {
        assertEquals(0, DayCountCalculator.days(d("2027-01-01"), d("2027-01-01"), ACTUAL_365))
        assertEquals(31, DayCountCalculator.days(d("2027-01-01"), d("2027-02-01"), ACTUAL_365))
        assertEquals(365, DayCountCalculator.days(d("2027-01-01"), d("2028-01-01"), ACTUAL_365))
        assertEquals(366, DayCountCalculator.days(d("2028-01-01"), d("2029-01-01"), ACTUAL_360))
    }

    @Test fun `30E360 counts whole months as thirty days`() {
        assertEquals(30, DayCountCalculator.days(d("2027-01-01"), d("2027-02-01"), THIRTY_360))
        assertEquals(90, DayCountCalculator.days(d("2027-01-01"), d("2027-04-01"), THIRTY_360))
        assertEquals(360, DayCountCalculator.days(d("2027-01-01"), d("2028-01-01"), THIRTY_360))
        assertEquals(120, DayCountCalculator.days(d("2026-12-17"), d("2027-04-17"), THIRTY_360))
    }

    @Test fun `30E360 treats the 31st as the 30th`() {
        assertEquals(31, DayCountCalculator.days(d("2027-01-31"), d("2027-03-01"), THIRTY_360)) // 60 + (1 - 30)
        assertEquals(28, DayCountCalculator.days(d("2027-01-31"), d("2027-02-28"), THIRTY_360)) // 30 + (28 - 30)
        assertEquals(60, DayCountCalculator.days(d("2027-01-31"), d("2027-03-31"), THIRTY_360)) // 60 + (30 - 30)
        assertEquals(0, DayCountCalculator.days(d("2027-01-30"), d("2027-01-31"), THIRTY_360))  // 30 -> 31 counts as 30 -> 30
    }

    @Test fun `30E360 is additive so splitting an interval changes nothing`() {
        val a = d("2027-01-15"); val b = d("2027-01-31"); val c = d("2027-02-28")
        assertEquals(
            DayCountCalculator.days(a, c, THIRTY_360),
            DayCountCalculator.days(a, b, THIRTY_360) + DayCountCalculator.days(b, c, THIRTY_360),
        )
    }

    @Test fun `actual-actual splits at year ends and uses each year's length`() {
        val parts = DayCountCalculator.parts(d("2027-12-01"), d("2028-02-01"), ACTUAL_ACTUAL)
        assertEquals(listOf(DayCountPart(31, 365), DayCountPart(31, 366)), parts)
    }

    @Test fun `actual-actual over a full leap year is exactly one year`() {
        assertEquals(listOf(DayCountPart(366, 366)), DayCountCalculator.parts(d("2028-01-01"), d("2029-01-01"), ACTUAL_ACTUAL))
    }

    @Test fun `same date has no day-count parts`() =
        assertTrue(DayCountCalculator.parts(d("2027-05-05"), d("2027-05-05"), THIRTY_360).isEmpty())

    @Test(expected = IllegalArgumentException::class) fun `end before start is rejected`() {
        DayCountCalculator.days(d("2027-02-01"), d("2027-01-01"), ACTUAL_365)
    }

    // ---------- rate conversion: annual = rate x periods-per-year
    private fun annual(rate: String, period: InterestRatePeriod, conv: com.daraza.app.domain.model.DayCountConvention, custom: Int? = null) =
        InterestRateConverter.annualRate(BigDecimal(rate), period, custom, conv)

    /** Exact comparison of numerator/denominator to the expected annual fraction. */
    private fun assertAnnual(expectedNum: String, expectedDen: String, actual: com.daraza.app.domain.finance.ExactRate) {
        val lhs = BigDecimal(expectedNum).multiply(actual.denominator)
        val rhs = BigDecimal(expectedDen).multiply(actual.numerator)
        assertEquals("annual rate mismatch", 0, lhs.compareTo(rhs))
    }

    @Test fun `monthly rate times twelve`() = assertAnnual("0.48", "1", annual("4", InterestRatePeriod.MONTHLY, THIRTY_360))
    @Test fun `quarterly rate times four`() = assertAnnual("0.48", "1", annual("12", InterestRatePeriod.QUARTERLY, THIRTY_360))
    @Test fun `half-yearly rate times two`() = assertAnnual("0.48", "1", annual("24", InterestRatePeriod.HALF_YEARLY, THIRTY_360))
    @Test fun `yearly rate is itself`() = assertAnnual("0.12", "1", annual("12", InterestRatePeriod.YEARLY, ACTUAL_365))
    @Test fun `daily rate times the year basis 365`() = assertAnnual("0.365", "1", annual("0.1", InterestRatePeriod.DAILY, ACTUAL_365))
    @Test fun `daily rate times the year basis 360`() = assertAnnual("0.36", "1", annual("0.1", InterestRatePeriod.DAILY, THIRTY_360))
    @Test fun `actual-actual uses the 365 nominal year for daily rates`() = assertAnnual("0.365", "1", annual("0.1", InterestRatePeriod.DAILY, ACTUAL_ACTUAL))
    @Test fun `weekly rate is basis over seven`() = assertAnnual("3.65", "7", annual("1", InterestRatePeriod.WEEKLY, ACTUAL_365))
    @Test fun `weekly rate on a 360 basis`() = assertAnnual("3.6", "7", annual("1", InterestRatePeriod.WEEKLY, ACTUAL_360))
    @Test fun `custom rate is basis over its days`() = assertAnnual("1.095", "1", annual("3", InterestRatePeriod.CUSTOM, ACTUAL_365, custom = 10)) // 3% x 365/10 = 109.5%

    @Test fun `a monthly rate is NOT annual divided by twelve`() {
        // 4% per month is 48% a year, never 4% / 12.
        assertAnnual("0.48", "1", annual("4", InterestRatePeriod.MONTHLY, THIRTY_360))
    }

    @Test(expected = IllegalArgumentException::class) fun `custom needs days`() { annual("3", InterestRatePeriod.CUSTOM, ACTUAL_365, custom = null) }

    // ---------- periodic (completed compounding period) rate
    private fun periodic(rate: String, period: InterestRatePeriod, comp: CompoundingFrequency, conv: com.daraza.app.domain.model.DayCountConvention, custom: Int? = null) =
        InterestRateConverter.periodicRate(annual(rate, period, conv, custom), comp, conv)

    @Test fun `12 percent per quarter compounded quarterly earns exactly 12 percent per period under any convention`() {
        for (conv in com.daraza.app.domain.model.DayCountConvention.entries) {
            assertAnnual("0.12", "1", periodic("12", InterestRatePeriod.QUARTERLY, CompoundingFrequency.QUARTERLY, conv))
        }
    }

    @Test fun `periodic rate for each compounding frequency`() {
        val a = annual("3", InterestRatePeriod.MONTHLY, THIRTY_360) // 36% a year
        assertAnnual("0.36", "1", InterestRateConverter.periodicRate(a, CompoundingFrequency.YEARLY, THIRTY_360))
        assertAnnual("0.36", "1", InterestRateConverter.periodicRate(a, CompoundingFrequency.ANNIVERSARY, THIRTY_360))
        assertAnnual("0.18", "1", InterestRateConverter.periodicRate(a, CompoundingFrequency.HALF_YEARLY, THIRTY_360))
        assertAnnual("0.09", "1", InterestRateConverter.periodicRate(a, CompoundingFrequency.QUARTERLY, THIRTY_360))
        assertAnnual("0.03", "1", InterestRateConverter.periodicRate(a, CompoundingFrequency.MONTHLY, THIRTY_360))
        assertAnnual("0.007", "1", InterestRateConverter.periodicRate(a, CompoundingFrequency.WEEKLY, THIRTY_360))  // 0.36 x 7/360
        assertAnnual("0.001", "1", InterestRateConverter.periodicRate(a, CompoundingFrequency.DAILY, THIRTY_360))   // 0.36 / 360
    }

    @Test fun `default day count by rate period`() {
        assertEquals(THIRTY_360, InterestConfiguration.defaultDayCountFor(InterestRatePeriod.MONTHLY))
        assertEquals(THIRTY_360, InterestConfiguration.defaultDayCountFor(InterestRatePeriod.QUARTERLY))
        assertEquals(THIRTY_360, InterestConfiguration.defaultDayCountFor(InterestRatePeriod.HALF_YEARLY))
        assertEquals(THIRTY_360, InterestConfiguration.defaultDayCountFor(InterestRatePeriod.YEARLY))
        assertEquals(ACTUAL_365, InterestConfiguration.defaultDayCountFor(InterestRatePeriod.DAILY))
        assertEquals(ACTUAL_365, InterestConfiguration.defaultDayCountFor(InterestRatePeriod.WEEKLY))
        assertEquals(ACTUAL_365, InterestConfiguration.defaultDayCountFor(InterestRatePeriod.CUSTOM))
    }

    // ---------- compounding schedule
    @Test fun `monthly boundaries clamp to month end but never drift`() {
        val b = CompoundingSchedule.boundariesUpTo(d("2027-01-31"), CompoundingFrequency.MONTHLY, d("2027-05-31"))
        assertEquals(listOf("2027-02-28", "2027-03-31", "2027-04-30", "2027-05-31").map(::d), b)
    }

    @Test fun `monthly boundaries in a leap year`() {
        val b = CompoundingSchedule.boundariesUpTo(d("2028-01-31"), CompoundingFrequency.MONTHLY, d("2028-03-31"))
        assertEquals(listOf("2028-02-29", "2028-03-31").map(::d), b)
    }

    @Test fun `anniversary boundaries from a leap day`() {
        val b = CompoundingSchedule.boundariesUpTo(d("2028-02-29"), CompoundingFrequency.ANNIVERSARY, d("2032-02-29"))
        assertEquals(listOf("2029-02-28", "2030-02-28", "2031-02-28", "2032-02-29").map(::d), b)
    }

    @Test fun `quarterly half-yearly and weekly and daily boundaries`() {
        assertEquals(listOf("2027-02-28", "2027-05-30").map(::d), CompoundingSchedule.boundariesUpTo(d("2026-11-30"), CompoundingFrequency.QUARTERLY, d("2027-06-30")).take(2))
        assertEquals(listOf("2027-07-01", "2028-01-01").map(::d), CompoundingSchedule.boundariesUpTo(d("2027-01-01"), CompoundingFrequency.HALF_YEARLY, d("2028-01-01")))
        assertEquals(listOf("2027-01-08", "2027-01-15").map(::d), CompoundingSchedule.boundariesUpTo(d("2027-01-01"), CompoundingFrequency.WEEKLY, d("2027-01-15")))
        assertEquals(listOf("2027-01-02", "2027-01-03").map(::d), CompoundingSchedule.boundariesUpTo(d("2027-01-01"), CompoundingFrequency.DAILY, d("2027-01-03")))
    }

    @Test fun `yearly and anniversary schedules are identical`() {
        val l = d("2027-03-15"); val to = d("2031-03-15")
        assertEquals(
            CompoundingSchedule.boundariesUpTo(l, CompoundingFrequency.YEARLY, to),
            CompoundingSchedule.boundariesUpTo(l, CompoundingFrequency.ANNIVERSARY, to),
        )
    }

    @Test fun `next boundary is strictly after the date`() {
        assertEquals(d("2027-03-01"), CompoundingSchedule.nextBoundaryAfter(d("2027-01-01"), CompoundingFrequency.MONTHLY, d("2027-02-01")))
        assertEquals(d("2027-02-01"), CompoundingSchedule.nextBoundaryAfter(d("2027-01-01"), CompoundingFrequency.MONTHLY, d("2027-01-31")))
    }
}
