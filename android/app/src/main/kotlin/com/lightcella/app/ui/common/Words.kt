package com.lightcella.app.ui.common

import java.text.NumberFormat
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Numbers, dates and times in the app's language. The app is in English only, so these do not follow the phone's
 * language, which would mix two languages on one line.
 */
object Words {
    private val locale = Locale.ENGLISH

    /** 1,543 */
    fun count(n: Int): String = NumberFormat.getIntegerInstance(locale).format(n)

    /** 1 file, 1,543 files */
    fun count(
        n: Int,
        one: String,
        many: String,
    ): String = "${count(n)} ${if (n == 1) one else many}"

    // Made once: a folder's screen formats a date for each of thousands of photos.
    private val dayFormat = DateTimeFormatter.ofPattern("d MMM yyyy", locale)
    private val monthFormat = DateTimeFormatter.ofPattern("MMMM yyyy", locale)

    /** 3 Nov 2026 */
    fun day(
        millis: Long,
        zone: TimeZone = TimeZone.getDefault(),
    ): String = dayFormat.format(Instant.ofEpochMilli(millis).atZone(zone.toZoneId()))

    /** December 2026 */
    fun month(
        millis: Long,
        zone: TimeZone = TimeZone.getDefault(),
    ): String = monthFormat.format(Instant.ofEpochMilli(millis).atZone(zone.toZoneId()))

    /** How long ago [then] was: "just now", "5 minutes ago", "yesterday", "on 3 Nov 2026". */
    fun ago(
        then: Long,
        now: Long,
        zone: TimeZone = TimeZone.getDefault(),
    ): String {
        val minutes = (now - then) / 60_000
        if (minutes < 1) return "just now"
        if (minutes < 60) return plural(minutes, "minute") + " ago"
        val days = daysBetween(then, now, zone)
        if (days == 0L) return plural(minutes / 60, "hour") + " ago"
        if (days == 1L) return "yesterday"
        if (days < 7) return "$days days ago"
        return "on " + day(then, zone)
    }

    private fun plural(
        n: Long,
        word: String,
    ) = if (n == 1L) "1 $word" else "$n ${word}s"

    /** Calendar days from [then] to [now] where the user is. */
    private fun daysBetween(
        then: Long,
        now: Long,
        zone: TimeZone,
    ): Long {
        fun dayNumber(millis: Long): Long {
            val c = Calendar.getInstance(zone).apply { timeInMillis = millis }
            return (millis + c.get(Calendar.ZONE_OFFSET) + c.get(Calendar.DST_OFFSET)) / 86_400_000
        }
        return dayNumber(now) - dayNumber(then)
    }
}
