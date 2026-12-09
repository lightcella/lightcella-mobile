package com.lightcella.app.data

import android.app.Application
import androidx.paging.PagingSource
import androidx.test.core.app.ApplicationProvider
import com.lightcella.core.BackupRecord
import com.lightcella.core.ScanPosition
import com.lightcella.core.ScannedMedia
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FolderItemsSourceTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    /** Items 1..[n] in folder 2, so that 3 is older than 4. */
    private fun database(n: Long) =
        BackupDatabase(context).also { db ->
            db.saveScan(
                (1L..n).map {
                    BackupRecord(
                        ScannedMedia(it, "external_primary", 2, "F", false, "IMG_$it.jpg", 0, it, it, 10),
                        0,
                    )
                },
                emptyList(),
                ScanPosition("v", 1, 0),
                emptyMap(),
            )
        }

    private fun source(db: BackupDatabase) = FolderItemsSource(db, 2, UnconfinedTestDispatcher())

    private fun PagingSource.LoadResult<Int, FolderItem>.page() = this as PagingSource.LoadResult.Page

    @Test
    fun theFirstPageHoldsTheNewestAndSaysHowManyFollow() =
        runTest {
            val db = database(10)
            val page = source(db).load(PagingSource.LoadParams.Refresh(null, 4, true)).page()
            assertEquals(listOf(10L, 9L, 8L, 7L), page.data.map { it.id })
            assertEquals(0, page.itemsBefore)
            assertEquals(6, page.itemsAfter)
            assertEquals(null, page.prevKey)
            assertEquals(4, page.nextKey)
            db.close()
        }

    @Test
    fun aPageInTheMiddleSaysHowManyComeBeforeAndAfter() =
        runTest {
            val db = database(10)
            val page = source(db).load(PagingSource.LoadParams.Refresh(3, 4, true)).page()
            assertEquals(listOf(7L, 6L, 5L, 4L), page.data.map { it.id })
            assertEquals(3, page.itemsBefore)
            assertEquals(3, page.itemsAfter)
            assertEquals(3, page.prevKey)
            assertEquals(7, page.nextKey)
            db.close()
        }

    @Test
    fun appendingAndPrependingTakeTheItemsNextToWhatIsLoaded() =
        runTest {
            val db = database(10)
            val source = source(db)
            val after = source.load(PagingSource.LoadParams.Append(7, 4, true)).page()
            assertEquals(listOf(3L, 2L, 1L), after.data.map { it.id })
            assertEquals(null, after.nextKey)
            assertEquals(0, after.itemsAfter)
            // Before offset 3 there are three items, though four are asked for.
            val before = source.load(PagingSource.LoadParams.Prepend(3, 4, true)).page()
            assertEquals(listOf(10L, 9L, 8L), before.data.map { it.id })
            assertEquals(null, before.prevKey)
            assertEquals(0, before.itemsBefore)
            db.close()
        }

    @Test
    fun anEmptyFolderIsAnEmptyPage() =
        runTest {
            val db = database(0)
            val page = source(db).load(PagingSource.LoadParams.Refresh(null, 4, true)).page()
            assertTrue(page.data.isEmpty())
            assertEquals(null, page.nextKey)
            assertEquals(0, page.itemsAfter)
            db.close()
        }

    @Test
    fun aReloadStartsHalfAPageBeforeTheItemInView() {
        val state =
            androidx.paging.PagingState<Int, FolderItem>(
                emptyList(),
                anchorPosition = 50,
                config = androidx.paging.PagingConfig(pageSize = 20, initialLoadSize = 40),
                leadingPlaceholderCount = 0,
            )
        val db = database(0)
        assertEquals(30, source(db).getRefreshKey(state))
        assertEquals(
            0,
            source(db).getRefreshKey(
                androidx.paging.PagingState(
                    emptyList(),
                    5,
                    androidx.paging.PagingConfig(pageSize = 20, initialLoadSize = 40),
                    0,
                ),
            ),
        )
        db.close()
    }

    @Test
    fun aReloadStartingPastTheEndOfAFolderThatShrankReadsItsLastWindow() =
        runTest {
            val db = database(10)
            // The window was chosen when the folder had more: item 100 of 10.
            val page = source(db).load(PagingSource.LoadParams.Refresh(100, 4, true)).page()
            assertEquals(listOf(4L, 3L, 2L, 1L), page.data.map { it.id })
            assertEquals(6, page.itemsBefore)
            assertEquals(0, page.itemsAfter)
            assertEquals(null, page.nextKey)
            db.close()
        }

    @Test
    fun aReloadOfAnEmptyFolderStaysEmptyWhateverTheKey() =
        runTest {
            val db = database(0)
            val page = source(db).load(PagingSource.LoadParams.Refresh(100, 4, true)).page()
            assertTrue(page.data.isEmpty())
            assertEquals(0, page.itemsAfter)
            db.close()
        }

    @Test
    fun theSourceCanJump() {
        val db = database(0)
        assertTrue(source(db).jumpingSupported)
        db.close()
    }
}
