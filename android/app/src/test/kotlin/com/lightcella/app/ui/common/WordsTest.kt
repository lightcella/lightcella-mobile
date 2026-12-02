package com.lightcella.app.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.TimeZone

class WordsTest {
    private val paris = TimeZone.getTimeZone("Europe/Paris")

    // 1 Dec 2026, 22:33 in Paris.
    private val now = 1_796_160_780_000L

    private fun ago(millisBefore: Long) = Words.ago(now - millisBefore, now, paris)

    @Test
    fun aCountTakesTheSingularForOne() {
        assertEquals("1 file", Words.count(1, "file", "files"))
        assertEquals("0 files", Words.count(0, "file", "files"))
        assertEquals("1,204 files", Words.count(1204, "file", "files"))
    }

    @Test
    fun recentTimesAreInMinutesThenHours() {
        assertEquals("just now", ago(30_000))
        assertEquals("1 minute ago", ago(60_000))
        assertEquals("59 minutes ago", ago(59 * 60_000L))
        assertEquals("1 hour ago", ago(61 * 60_000L))
        assertEquals("22 hours ago", ago(22 * 3_600_000L))
    }

    @Test
    fun olderTimesAreInCalendarDays() {
        // 23:30 the day before is yesterday, though less than a day ago.
        assertEquals("yesterday", ago(23 * 3_600_000L + 3 * 60_000))
        assertEquals("2 days ago", ago(2 * 86_400_000L))
        assertEquals("on 20 Nov 2026", ago(11 * 86_400_000L))
    }

    @Test
    fun countsHaveThousandsSeparators() {
        assertEquals("1,543", Words.count(1543))
        assertEquals("12", Words.count(12))
    }

    @Test
    fun daysAndMonthsAreInEnglishWhereTheUserIs() {
        assertEquals("1 Dec 2026", Words.day(now, paris))
        assertEquals("December 2026", Words.month(now, paris))
        // 23:30 on 30 Sep in UTC is already October in Paris.
        val lateSeptemberUtc = 1_790_811_000_000L
        assertEquals("1 Oct 2026", Words.day(lateSeptemberUtc, paris))
        assertEquals("September 2026", Words.month(lateSeptemberUtc, TimeZone.getTimeZone("UTC")))
    }
}
