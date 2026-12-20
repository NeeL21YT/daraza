package com.daraza.app.ui

import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.daraza.app.domain.model.LoanType
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RemindersAndCalendarUiTest : UiTestBase() {

    @Test fun dashboardCollectDayBellAndCalendarShowTodayAlerts() {
        val rahul = addBorrower("Rahul", "9876543210")
        // Fixed clock today = 2027-12-31. Lent on 2027-10-31 -> 2 months = 2027-12-31 Collect day today.
        addLoan(rahul, rupees = 5_000, lending = "2027-10-31", rate = "6", type = LoanType.OPEN_ENDED)

        launchApp()
        assertShown("Collect day & due alerts")
        assertShown("Rahul")

        // Open Reminders via header bell icon
        rule.onNodeWithContentDescription("Reminders and due dates").performClick()
        assertShown("Calendar & Reminders")
        assertShown("Action needed today")
        assertShown("Collect day")
        assertShown("Record payment")

        // Switch to inbuilt Calendar tab and check selected date agenda
        tap("Calendar")
        assertShown("December 2027")
        assertShown("Schedule for 31 Dec 2027")
        assertShown("Rahul")

        // Advance to next month (January 2028) and verify 31 Jan 2028 Collect day appears
        rule.onNodeWithContentDescription("Next month").performClick()
        assertShown("January 2028")
        tap("31")
        assertShown("Schedule for 31 Jan 2028")
        assertShown("Rahul")
    }

    @Test fun notificationSettingsPersistLeadDaysHourAndToggles() {
        launchApp()
        openTab("Settings")
        rule.onNodeWithTag("settings_notifications").performScrollTo().performClick()

        assertShown("Daily reminder notifications")
        assertShown("Advance notice before due / collect day")
        assertShown("Daily check time (IST)")

        tap("7 days")
        tap("6:00 PM")
        tap("Overdue loan alerts")

        rule.waitForIdle()
        val prefs = sync { container.settingsRepository.notificationPreferences.first() }
        assertEquals(7, prefs.dueSoonDays)
        assertEquals(18, prefs.reminderHour)
        assertFalse(prefs.overdueEnabled)
    }

    @Test fun calendarOpensDirectlyFromDashboardCalendarIconAndLoanShowsNextCollectDay() {
        val lakshmi = addBorrower("Lakshmi")
        addLoan(lakshmi, rupees = 10_000, lending = "2027-10-31", rate = "4", type = LoanType.OPEN_ENDED)

        launchApp()
        rule.onNodeWithContentDescription("Open collection calendar").performClick()
        assertShown("December 2027")
        assertShown("Schedule for 31 Dec 2027")
        assertShown("Lakshmi")

        tap("View loan")
        assertShown("Loan details")
        assertShown("Next collect day")
    }
}

