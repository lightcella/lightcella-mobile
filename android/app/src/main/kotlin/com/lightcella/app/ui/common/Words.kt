package com.lightcella.app.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.lightcella.app.R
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

    /** How long ago [then] was, in [Elapsed]: "just now", "5 minutes ago", "yesterday", "on 3 Nov 2026". */
    fun elapsed(
        then: Long,
        now: Long,
        zone: TimeZone = TimeZone.getDefault(),
    ): Elapsed {
        val minutes = (now - then) / 60_000
        if (minutes < 1) return Elapsed.JustNow
        if (minutes < 60) return Elapsed.Minutes(minutes.toInt())
        val days = daysBetween(then, now, zone)
        if (days == 0L) return Elapsed.Hours((minutes / 60).toInt())
        if (days == 1L) return Elapsed.Yesterday
        if (days < 7) return Elapsed.Days(days.toInt())
        return Elapsed.On(day(then, zone))
    }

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

/** How long ago something was, for [ago] to put in words. */
sealed interface Elapsed {
    data object JustNow : Elapsed

    data class Minutes(
        val n: Int,
    ) : Elapsed

    data class Hours(
        val n: Int,
    ) : Elapsed

    data object Yesterday : Elapsed

    data class Days(
        val n: Int,
    ) : Elapsed

    /** A week or more: the day itself. */
    data class On(
        val day: String,
    ) : Elapsed
}

/** How long ago [then] was: "just now", "5 minutes ago", "yesterday", "on 3 Nov 2026". */
@Composable
fun ago(
    then: Long,
    now: Long,
): String =
    when (val e = Words.elapsed(then, now)) {
        Elapsed.JustNow -> stringResource(R.string.words_just_now)
        is Elapsed.Minutes -> pluralStringResource(R.plurals.words_minutes_ago, e.n, e.n)
        is Elapsed.Hours -> pluralStringResource(R.plurals.words_hours_ago, e.n, e.n)
        Elapsed.Yesterday -> stringResource(R.string.words_yesterday)
        is Elapsed.Days -> pluralStringResource(R.plurals.words_days_ago, e.n, e.n)
        is Elapsed.On -> stringResource(R.string.words_on_day, e.day)
    }

/** A wait as the largest unit that holds it whole: "15 minutes", "2 hours", "90 seconds". */
@Composable
fun waitText(seconds: Long): String =
    when {
        seconds % DAY == 0L -> {
            pluralStringResource(R.plurals.wait_days, (seconds / DAY).toInt(), (seconds / DAY).toInt())
        }

        seconds % HOUR == 0L -> {
            pluralStringResource(R.plurals.wait_hours, (seconds / HOUR).toInt(), (seconds / HOUR).toInt())
        }

        seconds % MINUTE == 0L -> {
            pluralStringResource(
                R.plurals.wait_minutes,
                (seconds / MINUTE).toInt(),
                (
                    seconds /
                        MINUTE
                ).toInt(),
            )
        }

        else -> {
            pluralStringResource(R.plurals.wait_seconds, seconds.toInt(), seconds.toInt())
        }
    }

const val MINUTE = 60L
const val HOUR = 3600L
const val DAY = 86_400L
