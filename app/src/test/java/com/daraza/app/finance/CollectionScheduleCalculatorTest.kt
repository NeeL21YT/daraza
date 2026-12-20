package com.daraza.app.finance

import com.daraza.app.domain.finance.CollectionScheduleCalculator
import com.daraza.app.domain.finance.PortfolioCalculator
import com.daraza.app.domain.model.Borrower
import com.daraza.app.domain.model.CalendarEventKind
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.NotificationPreferences
import com.daraza.app.domain.model.ReminderKind
import com.daraza.app.finance.Fx.d
import com.daraza.app.finance.Fx.rs
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CollectionScheduleCalculatorTest {

    private fun borrower(id: String, name: String, archived: Boolean = false) =
        Borrower(id, name, "9876543210", null, null, null, Fx.T0, Fx.T0, archived)

    private fun snap(
        id: String,
        borrowerId: String,
        lending: String,
        type: LoanType = LoanType.OPEN_ENDED,
        maturity: String? = null,
        repayments: List<com.daraza.app.domain.model.Repayment> = emptyList(),
    ) = Fx.snapshot(
        Fx.loan(rs(10_000), lending, type, maturity, id = id).copy(borrowerId = borrowerId),
        Fx.config("4", lending),
        repayments = repayments.map { it.copy(loanId = id) },
    )

    @Test fun nextCollectDateStepsCalendarMonthsAndHandlesMonthEnds() {
        assertEquals(
            LocalDate.of(2027, 2, 28),
            CollectionScheduleCalculator.nextCollectDate(
                lendingDate = LocalDate.of(2027, 1, 31),
                period = InterestRatePeriod.MONTHLY,
                customPeriodDays = null,
                searchFrom = LocalDate.of(2027, 2, 10),
            ),
        )
        assertEquals(
            LocalDate.of(2027, 3, 31),
            CollectionScheduleCalculator.nextCollectDate(
                lendingDate = LocalDate.of(2027, 1, 31),
                period = InterestRatePeriod.MONTHLY,
                customPeriodDays = null,
                searchFrom = LocalDate.of(2027, 3, 1),
            ),
        )
        assertNull(
            CollectionScheduleCalculator.nextCollectDate(
                lendingDate = LocalDate.of(2027, 1, 1),
                period = InterestRatePeriod.DAILY,
                customPeriodDays = null,
                searchFrom = LocalDate.of(2027, 1, 5),
            ),
        )
    }

    @Test fun detectsOverdueDueTodayCollectDayAndUpcomingInPriorityOrder() {
        val asOf = d("2027-04-15")
        val bOverdue = borrower("b1", "Ravi")
        val bDueToday = borrower("b2", "Meera")
        val bCollectToday = borrower("b3", "Rahul")
        val bSoon = borrower("b4", "Asha")
        val bArchived = borrower("b5", "Hidden", archived = true)

        val snaps = listOf(
            snap("l1", "b1", "2027-01-01", LoanType.FIXED_TERM, "2027-04-10"),
            snap("l2", "b2", "2027-01-15", LoanType.FIXED_TERM, "2027-04-15"),
            snap("l3", "b3", "2027-02-15", LoanType.OPEN_ENDED, null),
            snap("l4", "b4", "2027-01-17", LoanType.FIXED_TERM, "2027-04-17"),
            snap("l5", "b5", "2027-02-15", LoanType.OPEN_ENDED, null),
        )
        val view = PortfolioCalculator.compute(listOf(bOverdue, bDueToday, bCollectToday, bSoon, bArchived), snaps, asOf)
        val feed = CollectionScheduleCalculator.compute(view, NotificationPreferences(dueSoonDays = 3), asOf)

        assertEquals(4, feed.items.size)
        assertEquals(
            listOf(ReminderKind.OVERDUE, ReminderKind.DUE_TODAY, ReminderKind.COLLECT_INTEREST_TODAY, ReminderKind.DUE_SOON),
            feed.items.map { it.kind },
        )
        assertEquals(5, feed.items[0].daysDelta)
        assertEquals(2, feed.items[3].daysDelta)
        assertEquals(3, feed.urgentCount)
        assertTrue(feed.items.none { it.borrowerId == "b5" })
    }

    @Test fun paymentRecordedOnCollectDayClearsTodayAlertAndMovesToNextCycle() {
        val asOf = d("2027-04-15")
        val b = borrower("b1", "Rahul")
        val paidToday = Fx.repayment("r1", "2027-04-15", interestPaise = 40_000, principalPaise = 0)
        val snaps = listOf(snap("l1", "b1", "2027-03-15", repayments = listOf(paidToday)))
        val view = PortfolioCalculator.compute(listOf(b), snaps, asOf)
        val feed = CollectionScheduleCalculator.compute(view, NotificationPreferences(dueSoonDays = 3), asOf)

        assertTrue(feed.items.isEmpty())
    }

    @Test fun eventsForMonthListsCollectDaysAndMaturitiesAcrossFutureMonth() {
        val asOf = d("2027-04-15")
        val bMonthly = borrower("b1", "Laxmi")
        val bFixed = borrower("b2", "Rahul")
        val snaps = listOf(
            snap("l1", "b1", "2027-04-01", LoanType.OPEN_ENDED, null),
            snap("l2", "b2", "2027-03-17", LoanType.FIXED_TERM, "2027-05-17"),
        )
        val view = PortfolioCalculator.compute(listOf(bMonthly, bFixed), snaps, asOf)
        val mayEvents = CollectionScheduleCalculator.eventsForMonth(view, YearMonth.of(2027, 5), asOf)

        assertEquals(listOf(CalendarEventKind.COLLECT_DAY), mayEvents[LocalDate.of(2027, 5, 1)]?.map { it.kind })
        assertEquals(listOf(CalendarEventKind.MATURITY_DUE), mayEvents[LocalDate.of(2027, 5, 17)]?.map { it.kind })
    }
}
