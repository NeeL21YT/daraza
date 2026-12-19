package com.daraza.app.util

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Fixed-pattern formatting (English by default, or Hindi month names when requested) so dates stay consistent. */
object DateFormatter {
    private val HINDI = Locale.forLanguageTag("hi-IN")
    private val DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
    private val DATE_HI = DateTimeFormatter.ofPattern("d MMM yyyy", HINDI)
    private val MONTH_YEAR = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH)
    private val MONTH_YEAR_HI = DateTimeFormatter.ofPattern("MMMM yyyy", HINDI)
    private val DATE_TIME = DateTimeFormatter.ofPattern("d MMM yyyy, h:mm a", Locale.ENGLISH)
    private val IST = ZoneId.of("Asia/Kolkata")

    fun format(date: LocalDate, hindi: Boolean = false): String = date.format(if (hindi) DATE_HI else DATE)
    fun formatMonthYear(month: YearMonth, hindi: Boolean = false): String = month.atDay(1).format(if (hindi) MONTH_YEAR_HI else MONTH_YEAR)
    fun format(instant: Instant): String = instant.atZone(IST).format(DATE_TIME)

    /** The date picker works in UTC milliseconds at midnight. */
    fun toPickerMillis(date: LocalDate): Long = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    fun fromPickerMillis(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
}
