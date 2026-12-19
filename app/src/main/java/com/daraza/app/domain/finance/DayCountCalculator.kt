package com.daraza.app.domain.finance

import com.daraza.app.domain.model.DayCountConvention
import java.math.BigDecimal
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** `days` elapsed measured by a convention, to be divided by [yearDays]. */
data class DayCountPart(val days: Long, val yearDays: Int)

/**
 * Day counting. Counting is end-exclusive: the interval [start, end) has `end - start` days, so a loan
 * lent on 1 Jan has accrued 0 days on 1 Jan and 31 actual days on 1 Feb.
 *
 * - ACTUAL_365 / ACTUAL_360: real calendar days.
 * - ACTUAL_ACTUAL: real days, split by calendar year, each part divided by that year's length (365 or 366).
 * - THIRTY_360 (30E/360, "Eurobond"): days = 360ΔY + 30ΔM + (min(D2,30) − min(D1,30)). Whole months are exactly 30 days.
 *   Additive: counting 1 Jan→15 Jan→1 Feb equals counting 1 Jan→1 Feb, so splitting an interval at a repayment never changes interest.
 */
object DayCountCalculator {

    fun days(start: LocalDate, end: LocalDate, convention: DayCountConvention): Long {
        require(!end.isBefore(start)) { "end $end is before start $start" }
        return when (convention) {
            DayCountConvention.THIRTY_360 -> days30E360(start, end)
            else -> ChronoUnit.DAYS.between(start, end)
        }
    }

    fun days30E360(start: LocalDate, end: LocalDate): Long {
        val d1 = minOf(start.dayOfMonth, 30)
        val d2 = minOf(end.dayOfMonth, 30)
        return 360L * (end.year - start.year) + 30L * (end.monthValue - start.monthValue) + (d2 - d1)
    }

    fun parts(start: LocalDate, end: LocalDate, convention: DayCountConvention): List<DayCountPart> {
        require(!end.isBefore(start)) { "end $end is before start $start" }
        if (start == end) return emptyList()
        return when (convention) {
            DayCountConvention.THIRTY_360 -> listOf(DayCountPart(days30E360(start, end), 360))
            DayCountConvention.ACTUAL_360 -> listOf(DayCountPart(ChronoUnit.DAYS.between(start, end), 360))
            DayCountConvention.ACTUAL_365 -> listOf(DayCountPart(ChronoUnit.DAYS.between(start, end), 365))
            DayCountConvention.ACTUAL_ACTUAL -> actualActualParts(start, end)
        }
    }

    private fun actualActualParts(start: LocalDate, end: LocalDate): List<DayCountPart> {
        val result = ArrayList<DayCountPart>()
        var year = start.year
        while (year <= end.year) {
            val segStart = maxOf(start, LocalDate.of(year, 1, 1))
            val segEnd = minOf(end, LocalDate.of(year + 1, 1, 1))
            val days = ChronoUnit.DAYS.between(segStart, segEnd)
            if (days > 0) result += DayCountPart(days, if (LocalDate.of(year, 1, 1).isLeapYear) 366 else 365)
            year++
        }
        return result
    }

    /** `base × annual × (elapsed time under [convention])`, unrounded (exactly one division per part). */
    fun accrual(base: BigDecimal, annual: ExactRate, start: LocalDate, end: LocalDate, convention: DayCountConvention): BigDecimal {
        var total = BigDecimal.ZERO
        for (part in parts(start, end, convention)) {
            total = total.add(annual.times(part.days, part.yearDays.toLong()).applyTo(base), InterestRateConverter.MC)
        }
        return total
    }
}
