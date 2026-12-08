package com.lightcella.app.work

import android.content.ContentValues
import android.os.Environment
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.lightcella.app.LightcellaApp
import com.lightcella.app.data.FakeMediaStore
import com.lightcella.app.data.MediaScanner
import com.lightcella.app.data.mountVolume
import com.lightcella.core.FolderRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.TimeUnit

/** After connecting: the phone's folders are proposed, and nothing is backed up until the user answers. */
@RunWith(RobolectricTestRunner::class)
class FirstSetupTest {
    private val app = ApplicationProvider.getApplicationContext<LightcellaApp>()
    private val index = Robolectric.setupContentProvider(FakeMediaStore::class.java, MediaStore.AUTHORITY)

    private fun photo(
        volume: String,
        id: Long,
        bucket: Long,
        name: String,
        path: String,
    ) = index.add(
        volume,
        ContentValues().apply {
            put("_id", id)
            put("_display_name", "IMG_$id.jpg")
            put("_size", 100)
            put("date_modified", 1_700_000_000)
            put("date_added", 1_700_000_000)
            put("datetaken", 1_699_999_999_000)
            put("bucket_id", bucket)
            put("bucket_display_name", name)
            put("media_type", MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE)
            put("generation_modified", id)
            put("relative_path", path)
            put("_data", path)
            put("is_trashed", 0)
        },
    )

    @Before
    fun setUp() {
        // Its own threads: arming runs the weekly job at once, which changes the queue from inside that change.
        RealQueue.start(app)
        mountVolume(app, primary = true, uuid = null)
        mountVolume(app, primary = false, uuid = "1A2B-3C4D", state = Environment.MEDIA_MOUNTED)
        photo(MediaStore.VOLUME_EXTERNAL_PRIMARY, 1, 7, "Camera", "DCIM/Camera/")
        photo(MediaStore.VOLUME_EXTERNAL_PRIMARY, 2, 8, "Camera", "Pictures/Camera/")
        photo(MediaStore.VOLUME_EXTERNAL_PRIMARY, 3, 9, "Screenshots", "Pictures/Screenshots/")
        photo("1a2b-3c4d", 4, 10, "Camera", "DCIM/Camera/")
        app.store.reset()
        app.status.clear()
    }

    @After
    fun tearDown() = RealQueue.stop()

    private fun backupQueued() =
        WorkManager
            .getInstance(app)
            .getWorkInfosForUniqueWork("backup")
            .get()
            .any { !it.state.isFinished }

    /** Arming runs the weekly job at once: what it queues is part of what finishing the setup leaves. */
    private fun weeklyJobRan() =
        RealQueue.await(app, "keep-alive", "the weekly job ran once") { works ->
            works.any {
                it.state == WorkInfo.State.ENQUEUED &&
                    it.nextScheduleTimeMillis > System.currentTimeMillis() + TimeUnit.DAYS.toMillis(1)
            }
        }

    private fun ruleOfBucket(bucket: Long) = app.store.rules()[bucket]

    @Test
    fun onlyThePhonesOwnCameraFolderIsProposedAndNothingIsScheduled() {
        Connections.offerFolders(app)
        assertEquals(FolderRule.Everything, ruleOfBucket(7))
        assertEquals(
            setOf(7L),
            app.store
                .rules()
                .filterValues { it != FolderRule.Off }
                .keys,
        )
        assertFalse(app.status.setupDone)
        assertFalse(backupQueued())
    }

    @Test
    fun aSecondListingKeepsWhatTheUserChose() {
        Connections.offerFolders(app)
        app.store.setRule(7, FolderRule.Off)
        app.store.setRule(9, FolderRule.Everything)
        Connections.offerFolders(app)
        assertEquals(FolderRule.Off, ruleOfBucket(7))
        assertEquals(FolderRule.Everything, ruleOfBucket(9))
    }

    @Test
    fun aChoiceOrTheNetworkBeforeTheAnswerStartsNoBackup() {
        Connections.offerFolders(app)
        Scheduler.backupSoon(app)
        Scheduler.restart(app)
        assertFalse(backupQueued())
    }

    @Test
    fun aFolderListedLaterShowsWhileChoosingAndStartsNoBackup() {
        shadowOf(app).grantPermissions(*MediaScanner.permissions.toTypedArray())
        Connections.offerFolders(app)
        photo(MediaStore.VOLUME_EXTERNAL_PRIMARY, 5, 11, "Trip", "Pictures/Trip/")
        Backup.scanIfIdle(app)
        assertTrue(app.store.folders().any { it.id == 11L })
        assertEquals(null, ruleOfBucket(11))
        assertFalse(backupQueued())
    }

    /** An install from before the first screen is set up already and never offers its folders again. */
    @Test
    fun anInstallThatWasSetUpBeforeStillListsNewFoldersOnRefresh() {
        shadowOf(app).grantPermissions(*MediaScanner.permissions.toTypedArray())
        app.status.setupDone = true
        photo(MediaStore.VOLUME_EXTERNAL_PRIMARY, 5, 11, "Trip", "Pictures/Trip/")
        Backup.scanIfIdle(app)
        assertTrue(app.store.folders().any { it.id == 11L })
    }

    @Test
    fun startBeginsTheFirstBackup() {
        Connections.offerFolders(app)
        Connections.finishSetup(app, start = true)
        weeklyJobRan()
        assertTrue(app.status.setupDone)
        assertTrue(app.status.startRequested)
        assertFalse(app.status.paused)
    }

    @Test
    fun notNowKeepsTheChoicesAndPausesWhenSomethingWasChosen() {
        Connections.offerFolders(app)
        Connections.finishSetup(app, start = false)
        weeklyJobRan()
        assertTrue(app.status.setupDone)
        assertTrue(app.status.paused)
        assertFalse(app.status.startRequested)
        assertEquals(FolderRule.Everything, ruleOfBucket(7))
        assertFalse(backupQueued())
    }

    @Test
    fun notNowWithNothingChosenStartsNothingAndDoesNotPause() {
        Connections.offerFolders(app)
        app.store.setRule(7, FolderRule.Off)
        Connections.finishSetup(app, start = false)
        weeklyJobRan()
        assertTrue(app.status.setupDone)
        assertFalse(app.status.paused)
        assertFalse(app.status.startRequested)
        assertFalse(backupQueued())
    }

    /** A run lost when the app was stopped by force is queued again at the app's next start, not at the next photo. */
    @Test
    fun theAppsStartQueuesARunLostWithItsStop() {
        shadowOf(app).grantPermissions(*MediaScanner.permissions.toTypedArray())
        Connections.offerFolders(app)
        app.status.setupDone = true
        Backup.scanIfIdle(app, schedule = false)
        assertFalse(backupQueued())
        Scheduler.arm(app)
        assertTrue(backupQueued())
    }
}
