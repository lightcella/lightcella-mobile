package com.lightcella.app.ui.folders

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.paging.LoadState
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.core.app.ApplicationProvider
import com.lightcella.app.data.BackupDatabase
import com.lightcella.app.data.FolderItemsSource
import com.lightcella.core.BackupRecord
import com.lightcella.core.ScanPosition
import com.lightcella.core.ScannedMedia
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Which months and limit lines a folder's grid shows: the real [withSeparators], over pages read from a database by a
 * real [Pager], so that the pages' edges and the order of the two kinds of separator are the library's, not a copy.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FolderEntriesTest {
    @get:Rule
    val rule = createComposeRule()

    private val current = mutableStateOf<Flow<PagingData<GridEntry>>?>(null)
    private var entries: LazyPagingItems<GridEntry>? = null
    private var contentSet = false

    private val context = ApplicationProvider.getApplicationContext<Application>()

    private fun millis(
        year: Int,
        month: Int,
        day: Int,
    ) = LocalDateTime
        .of(year, month, day, 12, 0)
        .atZone(ZoneId.systemDefault())
        .toInstant()
        .toEpochMilli()

    /** What the grid shows for items 1.. in folder 2, [taken] newest first, read [pageSize] at a time. */
    private fun shown(
        taken: List<Long>,
        since: Long?,
        pageSize: Int = 2,
    ): List<GridEntry> {
        val db = BackupDatabase(context)
        db.saveScan(
            taken.mapIndexed { i, at ->
                val id = i + 1L
                BackupRecord(ScannedMedia(id, "external_primary", 2, "F", false, "IMG_$id.jpg", 0, at, id, 10), 0)
            },
            emptyList(),
            ScanPosition("v", 1, 0),
            emptyMap(),
        )
        val flow =
            Pager(PagingConfig(pageSize = pageSize, initialLoadSize = pageSize, prefetchDistance = 1)) {
                FolderItemsSource(db, 2, Dispatchers.Unconfined)
            }.flow.map { it.withSeparators(since) }
        // The content is set once; each flow after the first is handed to it, and waited for until it has taken it.
        val previous = entries
        if (!contentSet) {
            rule.setContent { current.value?.let { entries = it.collectAsLazyPagingItems() } }
            contentSet = true
        }
        current.value = flow
        rule.waitUntil(timeoutMillis = 10_000) { rule.runOnIdle { entries !== previous } }
        val entries = entries!!
        // Asking for every item loads every page, as scrolling through them would.
        rule.waitUntil(timeoutMillis = 10_000) {
            rule.runOnIdle {
                for (i in 0 until entries.itemCount) entries[i]
                entries.loadState.refresh is LoadState.NotLoading && entries.itemSnapshotList.none { it == null }
            }
        }
        val all = rule.runOnIdle { entries.itemSnapshotList.items }
        db.close()
        return all
    }

    private fun List<GridEntry>.named() =
        map {
            when (it) {
                is GridEntry.Month -> "month"
                is GridEntry.Limit -> "limit"
                is GridEntry.Item -> "item ${it.item.id}"
            }
        }

    // Items are numbered from the newest, which is the first of the list given.

    @Test
    fun aMonthHeadsItsItemsNewestFirst() {
        val taken = listOf(millis(2025, 3, 20), millis(2025, 3, 2), millis(2025, 2, 27), millis(2024, 12, 31))
        // The newest is the last saved, so the ids run the other way.
        assertEquals(
            listOf("month", "item 4", "item 3", "month", "item 2", "month", "item 1"),
            shown(taken.reversed(), null).named(),
        )
    }

    @Test
    fun theSameMonthOfAnotherYearIsAnotherHeader() {
        val shown = shown(listOf(millis(2024, 3, 2), millis(2025, 3, 2)), null)
        assertEquals(listOf("month", "item 2", "month", "item 1"), shown.named())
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
        assertEquals(emptyList<GridEntry>(), shown(emptyList(), null))
        assertEquals(emptyList<GridEntry>(), shown(emptyList(), millis(2025, 1, 1)))
    }

    @Test
    fun aSinceRuleDrawsItsLineBeforeTheFirstItemItLeavesOutAndThatItemsMonth() {
        // From the 1st of March: 4 and 3 are in, 2 and 1 are out.
        val taken = listOf(millis(2025, 2, 1), millis(2025, 2, 27), millis(2025, 3, 2), millis(2025, 3, 20))
        assertEquals(
            listOf("month", "item 4", "item 3", "limit", "month", "item 2", "item 1"),
            shown(taken, millis(2025, 3, 1)).named(),
        )
    }

    @Test
    fun aMonthOnBothSidesOfTheLimitShowsOnBoth() {
        val shown = shown(listOf(millis(2025, 3, 2), millis(2025, 3, 20)), millis(2025, 3, 10))
        assertEquals(listOf("month", "item 2", "limit", "month", "item 1"), shown.named())
        // Their keys differ, as the grid asks.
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
    fun aLimitAboveEverythingComesFirst() {
        val taken = listOf(millis(2025, 3, 2), millis(2025, 3, 20))
        assertEquals(
            listOf("limit", "month", "item 2", "item 1"),
            shown(taken, millis(2026, 1, 1)).named(),
        )
    }

    @Test
    fun aLimitBelowEverythingDrawsNothing() {
        val taken = listOf(millis(2025, 3, 2), millis(2025, 3, 20))
        assertEquals(
            listOf("month", "item 2", "item 1"),
            shown(taken, millis(2020, 1, 1)).named(),
        )
    }

    @Test
    fun whereThePagesEndChangesNothing() {
        // Months and the limit fall on the edge of a page, in the middle of one, and across several.
        val taken =
            listOf(
                millis(2025, 1, 5),
                millis(2025, 2, 5),
                millis(2025, 2, 25),
                millis(2025, 3, 5),
                millis(2025, 3, 15),
                millis(2025, 3, 25),
                millis(2025, 4, 5),
            )
        val since = millis(2025, 3, 1)
        val whole = shown(taken, since, pageSize = 100).named()
        assertEquals(
            listOf("month", "item 7", "month", "item 6", "item 5", "item 4", "limit", "month", "item 3", "item 2") +
                listOf("month", "item 1"),
            whole,
        )
        for (size in 1..4) assertEquals("pages of $size", whole, shown(taken, since, pageSize = size).named())
    }
}
