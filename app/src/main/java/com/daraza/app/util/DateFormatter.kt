package com.daraza.app.util

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Fixed-pattern formatting (English month names, independent of the device language) so dates read the same everywhere. */
object DateFormatter {
    private val DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
    private val DATE_TIME = DateTimeFormatter.ofPattern("d MMM yyyy, h:mm a", Locale.ENGLISH)
    private val IST = ZoneId.of("Asia/Kolkata")

    fun format(date: LocalDate): String = date.format(DATE)
    fun format(instant: Instant): String = instant.atZone(IST).format(DATE_TIME)

    /** The date picker works in UTC milliseconds at midnight. */
    fun toPickerMillis(date: LocalDate): Long = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    fun fromPickerMillis(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
}
