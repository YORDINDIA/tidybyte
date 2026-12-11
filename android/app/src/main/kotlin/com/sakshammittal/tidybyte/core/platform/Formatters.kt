package com.sakshammittal.tidybyte.core.platform

import android.content.Context
import android.icu.text.ListFormatter
import android.text.format.Formatter
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** Locale-aware text for sizes, dates and lists. Pass the app locale; sizes use SI units, like iOS. */
object Formatters {
    fun fileSize(context: Context, bytes: Long): String = Formatter.formatFileSize(context, bytes)

    /** The rounded form for dashboards and the widget: "1.2 GB", not "1.23 GB". */
    fun shortFileSize(context: Context, bytes: Long): String = Formatter.formatShortFileSize(context, bytes)

    fun mediumDate(ms: Long, locale: Locale, zone: ZoneId = ZoneId.systemDefault()): String =
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(Instant.ofEpochMilli(ms).atZone(zone))

    fun dateTime(ms: Long, locale: Locale, zone: ZoneId = ZoneId.systemDefault()): String =
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale)
            .format(Instant.ofEpochMilli(ms).atZone(zone))

    fun list(items: List<String>, locale: Locale): String = ListFormatter.getInstance(locale).format(items)
}
