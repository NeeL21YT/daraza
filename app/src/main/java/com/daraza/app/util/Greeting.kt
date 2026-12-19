package com.daraza.app.util

import androidx.annotation.StringRes
import com.daraza.app.R

/** Time-of-day greeting. Pure so it is trivially testable; the UI supplies the hour. */
enum class Greeting(@StringRes val textRes: Int) {
    MORNING(R.string.greeting_morning),
    AFTERNOON(R.string.greeting_afternoon),
    EVENING(R.string.greeting_evening),
    LATE_NIGHT(R.string.greeting_hello),
    ;

    companion object {
        /** [hourOfDay] is 0..23 in the user's local time. */
        fun forHour(hourOfDay: Int): Greeting = when (hourOfDay) {
            in 5..11 -> MORNING
            in 12..16 -> AFTERNOON
            in 17..21 -> EVENING
            else -> LATE_NIGHT
        }
    }
}
