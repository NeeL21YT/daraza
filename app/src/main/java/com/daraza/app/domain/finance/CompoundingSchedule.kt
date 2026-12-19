package com.daraza.app.domain.finance

import com.daraza.app.domain.model.CompoundingFrequency
import java.time.LocalDate

/**
 * The dates on which interest is capitalised, counted from the lending date.
 *
 * Every date is computed from the ORIGINAL lending date (never from the previous boundary), so there is no drift:
 *  - lent 31 Jan, monthly: 28 Feb (29 in a leap year), 31 Mar, 30 Apr, 31 May …
 *  - lent 29 Feb 2028, yearly/anniversary: 28 Feb 2029, 28 Feb 2030, 28 Feb 2031, 29 Feb 2032 …
 * When the lending day does not exist in the target month the last day of that month is used (java.time clamping).
 *
 * A compounding period is "complete" when it runs from one boundary to the next, whatever its actual number of days.
 */
object CompoundingSchedule {

    fun boundary(lendingDate: LocalDate, frequency: CompoundingFrequency, k: Long): LocalDate {
        require(k >= 1) { "k must be >= 1" }
        return when (frequency) {
            CompoundingFrequency.NONE -> throw IllegalArgumentException("SIMPLE interest has no compounding schedule")
            CompoundingFrequency.DAILY -> lendingDate.plusDays(k)
            CompoundingFrequency.WEEKLY -> lendingDate.plusDays(7 * k)
            CompoundingFrequency.MONTHLY -> lendingDate.plusMonths(k)
            CompoundingFrequency.QUARTERLY -> lendingDate.plusMonths(3 * k)
            CompoundingFrequency.HALF_YEARLY -> lendingDate.plusMonths(6 * k)
            CompoundingFrequency.YEARLY, CompoundingFrequency.ANNIVERSARY -> lendingDate.plusYears(k)
        }
    }

    /** All boundaries in (lendingDate, upTo], ascending. */
    fun boundariesUpTo(lendingDate: LocalDate, frequency: CompoundingFrequency, upTo: LocalDate): List<LocalDate> {
        val result = ArrayList<LocalDate>()
        var k = 1L
        while (true) {
            val b = boundary(lendingDate, frequency, k)
            if (b.isAfter(upTo)) return result
            result += b
            k++
        }
    }

    /** The first boundary strictly after [date]. */
    fun nextBoundaryAfter(lendingDate: LocalDate, frequency: CompoundingFrequency, date: LocalDate): LocalDate {
        var k = 1L
        while (true) {
            val b = boundary(lendingDate, frequency, k)
            if (b.isAfter(date)) return b
            k++
        }
    }
}
