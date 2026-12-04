package com.sakshammittal.tidybyte.core.platform

import android.content.Context
import android.icu.text.ListFormatter
import android.text.format.DateFormat
import android.text.format.Formatter
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale

/** Locale-aware text for sizes, dates, weekdays and lists. Pass the app locale; sizes use SI units, like iOS. */
object Formatters {
    fun fileSize(context: Context, bytes: Long): String = Formatter.formatFileSize(context, bytes)

    fun mediumDate(ms: Long, locale: Locale, zone: ZoneId = ZoneId.systemDefault()): String =
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(Instant.ofEpochMilli(ms).atZone(zone))

    fun monthYear(ms: Long, locale: Locale, zone: ZoneId = ZoneId.systemDefault()): String =
        DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "MMMMyyyy"), locale)
            .format(Instant.ofEpochMilli(ms).atZone(zone))

    fun dateTime(ms: Long, locale: Locale, zone: ZoneId = ZoneId.systemDefault()): String =
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale)
            .format(Instant.ofEpochMilli(ms).atZone(zone))

    /** [isoDay] is 1-7, Monday = 1, as `reminderWeekday`. */
    fun weekdayName(isoDay: Int, locale: Locale): String = DayOfWeek.of(isoDay).getDisplayName(TextStyle.FULL, locale)

    fun list(items: List<String>, locale: Locale): String = ListFormatter.getInstance(locale).format(items)
}
