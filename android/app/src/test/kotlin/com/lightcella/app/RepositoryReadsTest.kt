package com.lightcella.app

import android.Manifest
import android.content.Context
import android.database.sqlite.SQLiteException
import android.provider.MediaStore
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.lightcella.app.data.FakeMediaStore
import com.lightcella.app.data.Problem
import com.lightcella.app.data.mountVolume
import com.lightcella.core.BackupRecord
import com.lightcella.core.BackupState
import com.lightcella.core.FolderRule
import com.lightcella.core.ScanPosition
import com.lightcella.core.ScannedMedia
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import kotlin.coroutines.CoroutineContext

/**
 * The repository's reads of the state: one that started earlier and ends later never shows over a newer one, and one
 * that fails leaves the screens as they were rather than crashing the app.
 */
@RunWith(RobolectricTestRunner::class)
class RepositoryReadsTest {
    /** Holds what it is handed until the test runs it, in the order the test picks. */
    private class Queue : CoroutineDispatcher() {
        val tasks = ArrayDeque<Runnable>()

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            tasks += block
        }

        fun runFirst() = tasks.removeFirst().run()

        fun runLast() = tasks.removeLast().run()
    }

    private val app = ApplicationProvider.getApplicationContext<LightcellaApp>()
    private val main = Queue()
    private val io = Queue()

    /** On a phone, an exception that reaches the scope crashes the app. */
    private val crashes = mutableListOf<Throwable>()
    private val repository =
        BackupRepository(
            app,
            CoroutineScope(
                SupervisorJob() + main +
                    CoroutineExceptionHandler {
                        _,
                        e,
                        ->
                        crashes += e
                    },
            ),
            io,
        )
    private val index = Robolectric.setupContentProvider(FakeMediaStore::class.java, MediaStore.AUTHORITY)

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            app,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        app.getSharedPreferences("credentials", Context.MODE_PRIVATE).edit { putString("connection", "sealed") }
        app.status.setupDone = true
        shadowOf(app).grantPermissions(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.ACCESS_MEDIA_LOCATION,
        )
        mountVolume(app, primary = true, uuid = null)
        settle()
    }

    /** Everything queued, in order, until nothing is left. */
    private fun settle() {
        while (main.tasks.isNotEmpty() || io.tasks.isNotEmpty()) {
            if (main.tasks.isNotEmpty()) main.runFirst() else io.runFirst()
        }
    }

    private val state get() = repository.state.value

    @Test
    fun aReadThatStartedEarlierAndEndsLaterDoesNotShow() {
        // A pull to refresh, with its scan, then a read after a change.
        repository.refresh(scan = true)
        repository.refresh()
        main.runFirst()
        main.runFirst()
        assertTrue(state.refreshing)
        // The pull to refresh reads first; the folder is turned on; the second read sees it.
        io.runFirst()
        app.store.setRule(9, FolderRule.Everything)
        io.runFirst()
        // The second read's answer reaches the main thread first.
        main.runLast()
        assertEquals(FolderRule.Everything, state.rules[9])
        main.runFirst()
        assertEquals(FolderRule.Everything, state.rules[9])
        // Its own scan is over, though its read did not show.
        assertFalse(state.refreshing)
        assertEquals(emptyList<Throwable>(), crashes)
    }

    @Test
    fun whatIsMissingIsAskedAboutAgainOnAConnectedPhone() {
        addSent()
        repository.backUpWhatIsMissing()
        settle()
        assertEquals(BackupState.PENDING, app.store.find(1)!!.state)
    }

    private fun addSent() {
        app.store.setRule(1, FolderRule.Everything)
        app.store.saveScan(
            listOf(
                BackupRecord(
                    ScannedMedia(1, "external_primary", 1, "Camera", false, "IMG_1.jpg", 1, 1, 1, 10),
                    firstSeenAt = 1,
                    state = BackupState.UPLOADED,
                ),
            ),
            emptyList(),
            ScanPosition("v", 1, 0),
            emptyMap(),
        )
    }

    @Test
    fun whatIsMissingIsNotBackedUpForAPhoneThatWasDisconnectedMeanwhile() {
        addSent()
        app.getSharedPreferences("credentials", Context.MODE_PRIVATE).edit { clear() }
        repository.backUpWhatIsMissing()
        settle()
        assertEquals(BackupState.UPLOADED, app.store.find(1)!!.state)
        val runs = WorkManager.getInstance(app).getWorkInfosForUniqueWork("backup").get()
        assertTrue(runs.none { !it.state.isFinished })
    }

    @Test
    fun aPullToRefreshWithoutAccessToThePhotosShowsTheProblem() {
        shadowOf(app).denyPermissions(Manifest.permission.READ_MEDIA_IMAGES)
        repository.refresh(scan = true)
        settle()
        assertEquals(Problem.NO_PERMISSION, state.problem)
        assertFalse(state.refreshing)
        assertEquals(emptyList<Throwable>(), crashes)
    }

    @Test
    fun aScanThatFailsLeavesTheScreenAsItWas() {
        val shown = state
        index.failure = IllegalArgumentException("Volume external_primary not found")
        repository.refresh(scan = true)
        settle()
        assertFalse(state.refreshing)
        assertEquals(shown.counts, state.counts)
        assertEquals(emptyList<Throwable>(), crashes)
    }

    @Test
    fun aReadOfTheStoreThatFailsLeavesTheScreenAsItWas() {
        app.store.writableDatabase.execSQL("DROP TABLE records")
        repository.refresh(scan = true)
        settle()
        assertFalse(state.refreshing)
        assertEquals(emptyList<Throwable>(), crashes)
    }

    @Test
    fun aFailedReadDoesNotStopTheNextOne() {
        index.failure = IllegalArgumentException("Volume external_primary not found")
        repository.refresh(scan = true)
        settle()
        index.failure = null
        app.store.setRule(9, FolderRule.Everything)
        repository.refresh(scan = true)
        settle()
        assertEquals(FolderRule.Everything, state.rules[9])
        assertFalse(state.refreshing)
    }
}
