package com.lightcella.app.ui.folders

import android.net.Uri
import com.lightcella.app.data.FolderItem
import com.lightcella.app.data.Thumbnail
import com.lightcella.core.BackupState
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDateTime
import java.time.ZoneId

/** Which months and limit lines a folder's grid shows; Robolectric for the [Uri] of an item's thumbnail. */
@RunWith(RobolectricTestRunner::class)
class FolderEntriesTest {
    private val zone = ZoneId.systemDefault()

    private fun millis(
        year: Int,
        month: Int,
        day: Int,
    ) = LocalDateTime
        .of(year, month, day, 12, 0)
        .atZone(zone)
        .toInstant()
        .toEpochMilli()

    private fun item(
        id: Long,
        taken: Long,
    ) = FolderItem(
        id,
        Thumbnail(Uri.parse("content://media/external_primary/images/media/$id"), false, 0),
        taken,
        BackupState.PENDING,
        null,
    )

    /** What the paging library does with a generator: asks it for every neighbouring pair, and for both ends. */
    private fun <T : Any> List<T>.separated(generator: (T?, T?) -> T?): List<T> {
        val out = ArrayList<T>()
        for (i in 0..size) {
            val before = getOrNull(i - 1)
            val after = getOrNull(i)
            generator(before, after)?.let { out += it }
            if (after != null) out += after
        }
        return out
    }

    private fun entries(
        items: List<FolderItem>,
        since: Long?,
    ): List<GridEntry> {
        val withLimit =
            items.map<FolderItem, GridEntry> { GridEntry.Item(it) }.separated { before, after ->
                limitBetween((before as? GridEntry.Item)?.item, (after as? GridEntry.Item)?.item, since)
            }
        return withLimit.separated { before, after -> monthBetween(before, after, since) }
    }

    private fun GridEntry.shown() =
        when (this) {
            is GridEntry.Month -> "month"
            is GridEntry.Limit -> "limit"
            is GridEntry.Item -> "item ${item.id}"
        }

    @Test
    fun aMonthHeadsItsItemsNewestFirst() {
        val items =
            listOf(
                item(5, millis(2025, 3, 20)),
                item(4, millis(2025, 3, 2)),
                item(3, millis(2025, 2, 27)),
                item(2, millis(2024, 12, 31)),
            )
        assertEquals(
            listOf("month", "item 5", "item 4", "month", "item 3", "month", "item 2"),
            entries(items, null).map { it.shown() },
        )
    }

    @Test
    fun theSameMonthOfAnotherYearIsAnotherHeader() {
        val items = listOf(item(2, millis(2025, 3, 2)), item(1, millis(2024, 3, 2)))
        val shown = entries(items, null)
        assertEquals(listOf("month", "item 2", "month", "item 1"), shown.map { it.shown() })
        assertEquals(
            2,
            shown
                .filterIsInstance<GridEntry.Month>()
                .map { it.key }
                .toSet()
                .size,
        )
    }

    @Test
    fun noItemsAreNoEntries() {
        assertEquals(emptyList<GridEntry>(), entries(emptyList(), null))
        assertEquals(emptyList<GridEntry>(), entries(emptyList(), millis(2025, 1, 1)))
    }

    @Test
    fun aSinceRuleDrawsItsLineBeforeTheFirstItemItLeavesOut() {
        val items =
            listOf(
                item(4, millis(2025, 3, 20)),
                item(3, millis(2025, 3, 2)),
                item(2, millis(2025, 2, 27)),
                item(1, millis(2025, 2, 1)),
            )
        // From the 1st of March: 4 and 3 are in, 2 and 1 are out.
        assertEquals(
            listOf("month", "item 4", "item 3", "limit", "month", "item 2", "item 1"),
            entries(items, millis(2025, 3, 1)).map { it.shown() },
        )
    }

    @Test
    fun aMonthOnBothSidesOfTheLimitShowsOnBoth() {
        val items = listOf(item(2, millis(2025, 3, 20)), item(1, millis(2025, 3, 2)))
        val shown = entries(items, millis(2025, 3, 10))
        assertEquals(listOf("month", "item 2", "limit", "month", "item 1"), shown.map { it.shown() })
        // Their keys differ, as the grid asks.
        val months = shown.filterIsInstance<GridEntry.Month>()
        assertEquals(2, months.map { it.key }.toSet().size)
    }

    @Test
    fun aLimitAboveEverythingComesFirst() {
        val items = listOf(item(2, millis(2025, 3, 20)), item(1, millis(2025, 3, 2)))
        assertEquals(
            listOf("limit", "month", "item 2", "item 1"),
            entries(items, millis(2026, 1, 1)).map { it.shown() },
        )
    }

    @Test
    fun aLimitBelowEverythingDrawsNothing() {
        val items = listOf(item(2, millis(2025, 3, 20)), item(1, millis(2025, 3, 2)))
        assertEquals(
            listOf("month", "item 2", "item 1"),
            entries(items, millis(2020, 1, 1)).map { it.shown() },
        )
    }
}
