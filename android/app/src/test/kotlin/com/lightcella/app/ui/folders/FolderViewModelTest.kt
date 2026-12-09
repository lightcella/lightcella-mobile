package com.lightcella.app.ui.folders

import android.Manifest
import android.provider.MediaStore
import androidx.compose.runtime.snapshots.Snapshot
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.lightcella.app.BackupRepository
import com.lightcella.app.LightcellaApp
import com.lightcella.app.MainDispatcherRule
import com.lightcella.app.data.FakeMediaStore
import com.lightcella.app.data.mountVolume
import com.lightcella.core.BackupRecord
import com.lightcella.core.BackupState
import com.lightcella.core.FolderRule
import com.lightcella.core.Pick
import com.lightcella.core.ScanPosition
import com.lightcella.core.ScannedMedia
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * What a folder's screen asks of the store, and when: the items deleted in the web app are asked about before they
 * are picked, a selection forgets what was deleted from under it, and a range is read from the database, not from
 * what the grid has loaded.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class FolderViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val app = ApplicationProvider.getApplicationContext<LightcellaApp>()
    private val scheduler get() = main.dispatcher.scheduler
    private val repository = BackupRepository(app, CoroutineScope(SupervisorJob() + main.dispatcher), main.dispatcher)

    @Suppress("unused")
    private val index = Robolectric.setupContentProvider(FakeMediaStore::class.java, MediaStore.AUTHORITY)

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            app,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        app.status.setupDone = true
        shadowOf(app).grantPermissions(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.ACCESS_MEDIA_LOCATION,
        )
        mountVolume(app, primary = true, uuid = null)
        // Items 1..6 in folder 2, the newest the highest; the fourth was deleted in the web app.
        app.store.saveScan(
            (1L..6L).map {
                BackupRecord(ScannedMedia(it, "external_primary", 2, "F", false, "IMG_$it.jpg", 0, it, it, 10), 0)
            },
            emptyList(),
            ScanPosition("v", 1, 0),
            emptyMap(),
        )
        app.store.setRule(2, FolderRule.Off)
        app.store.save(app.store.find(4)!!.copy(state = BackupState.BLOCKED, contentHash = "h", size = 7))
    }

    /** What a frame does on a phone: lets what watches the selection see it. */
    private fun settle() {
        Snapshot.sendApplyNotifications()
        scheduler.runCurrent()
    }

    private fun model() = FolderViewModel(repository, app.store, 2, main.dispatcher).also { scheduler.runCurrent() }

    @Test
    fun backingUpItemsDeletedInTheWebAppAsksFirstAndChangesNothing() {
        val model = model()
        model.selection.value = setOf(3L, 4L)
        model.pick(Pick.ALWAYS)
        scheduler.runCurrent()
        assertEquals(setOf(3L, 4L), model.asking.value!!.selected)
        assertEquals(setOf(4L), model.asking.value!!.deleted)
        assertNull(app.store.find(3)!!.pick)
        assertNull(app.store.find(4)!!.pick)
        assertEquals(setOf(3L, 4L), model.selection.value)
    }

    @Test
    fun cancellingTheQuestionLeavesTheSelectionAndThePicksAsTheyWere() {
        val model = model()
        model.selection.value = setOf(3L, 4L)
        model.pick(Pick.ALWAYS)
        scheduler.runCurrent()
        model.answer(false)
        scheduler.runCurrent()
        assertNull(model.asking.value)
        assertNull(app.store.find(3)!!.pick)
        assertEquals(setOf(3L, 4L), model.selection.value)
    }

    @Test
    fun backingUpAnywayPicksTheDeletedOnesAnywayAndTheRestAlways() {
        val model = model()
        model.selection.value = setOf(3L, 4L)
        model.pick(Pick.ALWAYS)
        scheduler.runCurrent()
        model.answer(true)
        scheduler.runCurrent()
        assertEquals(Pick.ANYWAY, app.store.find(4)!!.pick)
        assertEquals(Pick.ALWAYS, app.store.find(3)!!.pick)
        assertTrue(model.selection.value.isEmpty())
        assertNull(model.asking.value)
    }

    @Test
    fun pickingItemsNotDeletedAsksNothing() {
        val model = model()
        model.selection.value = setOf(2L, 3L)
        model.pick(Pick.ALWAYS)
        scheduler.runCurrent()
        assertNull(model.asking.value)
        assertEquals(Pick.ALWAYS, app.store.find(2)!!.pick)
        assertTrue(model.selection.value.isEmpty())
    }

    @Test
    fun theSelectionKnowsWhetherOneOfItsItemsWasPickedByHand() {
        val model = model()
        app.store.setPick(listOf(5L), Pick.ALWAYS)
        model.selection.value = setOf(2L)
        settle()
        assertFalse(model.picked.value)
        model.selection.value = setOf(2L, 5L)
        settle()
        assertTrue(model.picked.value)
    }

    @Test
    fun anItemDeletedFromTheDeviceLeavesTheSelection() {
        val model = model()
        model.selection.value = setOf(2L, 3L)
        settle()
        app.store.saveScan(emptyList(), listOf(3L), ScanPosition("v", 1, 0), emptyMap())
        repository.refresh()
        settle()
        assertEquals(setOf(2L), model.selection.value)
    }

    @Test
    fun aRangeIsReadFromTheDatabaseInTheOrderOfTheGrid() =
        runTest(main.dispatcher) {
            val model = model()
            // Newest first: 6, 5, 4, 3, 2, 1. Both ends are part of it, whatever the order they are given in.
            assertEquals(setOf(5L, 4L, 3L), model.between(5, 3))
            assertEquals(setOf(5L, 4L, 3L), model.between(3, 5))
        }

    @Test
    fun theCountsAreThoseOfItsFolderOnly() {
        val model = model()
        // Item 4 is blocked, none waiting in an Off folder; a pick is counted.
        app.store.setPick(listOf(2L), Pick.ALWAYS)
        repository.refresh()
        scheduler.runCurrent()
        assertEquals(1, model.counts.value!!.picked)
    }

    @Suppress("unused")
    private val work get() = WorkManager.getInstance(app)
}
