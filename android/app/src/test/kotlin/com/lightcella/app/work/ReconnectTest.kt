package com.lightcella.app.work

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import com.lightcella.app.AppState
import com.lightcella.app.LightcellaApp
import com.lightcella.app.data.Connection
import com.lightcella.app.data.FakeMediaStore
import com.lightcella.app.data.Folder
import com.lightcella.app.data.MediaScanner
import com.lightcella.app.data.Problem
import com.lightcella.app.data.mountVolume
import com.lightcella.core.BackupState
import com.lightcella.core.FolderRule
import com.lightcella.core.Pick
import com.lightcella.core.RunOutcome
import com.lightcella.core.Waiting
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

/** Disconnecting and connecting again: the user's choices stay, what the server said does not. */
@RunWith(RobolectricTestRunner::class)
class ReconnectTest {
    private val app = ApplicationProvider.getApplicationContext<LightcellaApp>()
    private val index = Robolectric.setupContentProvider(FakeMediaStore::class.java, MediaStore.AUTHORITY)
    private val camera = 7L
    private val other = 9L

    private fun photo(
        id: Long,
        bucket: Long,
        path: String,
    ) = index.add(
        MediaStore.VOLUME_EXTERNAL_PRIMARY,
        ContentValues().apply {
            put("_id", id)
            put("_display_name", "IMG_$id.jpg")
            put("_size", 100)
            put("date_modified", 1_700_000_000)
            put("date_added", 1_700_000_000)
            put("datetaken", 1_699_999_999_000)
            put("bucket_id", bucket)
            put("bucket_display_name", path.trimEnd('/').substringAfterLast('/'))
            put("media_type", MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE)
            put("generation_modified", id)
            put("relative_path", path)
            put("_data", path)
            put("is_trashed", 0)
        },
    )

    private fun stateOf(id: Long) = app.store.find(id)!!.state

    @Before
    fun setUp() {
        RealQueue.start(app)
        shadowOf(app).grantPermissions(*MediaScanner.permissions.toTypedArray())
        mountVolume(app, primary = true, uuid = null)
        photo(1, camera, "DCIM/Camera/")
        photo(2, other, "Pictures/Other/")
        Connections.offerFolders(app)
    }

    @After
    fun tearDown() = RealQueue.stop()

    private fun reconnect() {
        Connections.forget(app)
        Connections.offerFolders(app)
    }

    @Test
    fun newPhotosOnlyStillLeavesOutTheOldOnesAndTakesThoseAddedMeanwhile() {
        // Seen before the rule was set: a record that the listing makes again would be first seen after it.
        val now = System.currentTimeMillis() / 1000
        app.store.save(app.store.find(2)!!.copy(firstSeenAt = now - 10))
        app.store.setRule(other, FolderRule.FromNow(now - 5))
        Connections.forget(app)
        photo(3, other, "Pictures/Other/")
        Connections.offerFolders(app)
        assertEquals(BackupState.EXCLUDED, stateOf(2))
        assertEquals(BackupState.PENDING, stateOf(3))
    }

    @Test
    fun theChoicesStayAndTheCameraFolderIsNotTurnedOnAgain() {
        app.store.setRule(camera, FolderRule.Off)
        app.store.setRule(other, FolderRule.Everything)
        app.store.setPick(listOf(2L), Pick.NEVER)
        app.status.useMobileData = true
        reconnect()
        assertEquals(mapOf(camera to FolderRule.Off, other to FolderRule.Everything), app.store.rules())
        assertEquals(BackupState.EXCLUDED, stateOf(2))
        assertTrue(app.status.useMobileData)
    }

    @Test
    fun whatWasSentWaitsAgainAndNothingIsQueuedBeforeTheAnswer() {
        app.status.setupDone = true
        app.store.save(app.store.find(1)!!.copy(state = BackupState.UPLOADED))
        reconnect()
        assertEquals(BackupState.PENDING, stateOf(1))
        assertFalse(app.status.setupDone)
        Scheduler.backupSoon(app, unscanned = true)
        assertTrue(RealQueue.works(app, "backup").all { it.state.isFinished })
    }

    /** As a job of *Back up now* does, which starts without asking the queue. */
    @Test
    fun aRunBeforeTheAnswerDoesNotStart() {
        // A connection is stored: a run that started would fail to read it, and count that.
        app.getSharedPreferences("credentials", Context.MODE_PRIVATE).edit { putString("connection", "sealed") }
        assertTrue(app.credentials.exists())
        assertEquals(RunOutcome.NEEDS_USER, Backup.run(app, null, StopSignal(manual = true)))
        assertEquals(0, app.status.keystoreFailures)
    }

    @Test
    fun aNewConnectionStartsCleanWhenForgettingTheLastWasCutShort() {
        app.status.paused = true
        app.status.setupDone = true
        app.status.retryDueAt = 5
        app.status.setProblem(Problem.EXPIRED, 1000)
        app.store.save(app.store.find(1)!!.copy(state = BackupState.UPLOADED))
        // Robolectric has no Keystore: the connection itself may not be stored.
        Connections.adopt(app, Connection("https://photos.example/", "p", "Phone", null))
        assertFalse(app.status.paused)
        assertFalse(app.status.setupDone)
        assertEquals(0L, app.status.retryDueAt)
        assertEquals(null, app.status.problem)
        assertEquals(BackupState.PENDING, stateOf(1))
    }

    @Test
    fun aResetIsANewInstallsProposal() {
        app.store.setRule(camera, FolderRule.Off)
        app.store.setRule(other, FolderRule.Everything)
        app.store.setPick(listOf(2L), Pick.ALWAYS)
        app.status.useMobileData = true
        app.status.withoutLocation = true
        Connections.resetChoices(app)
        assertEquals(mapOf(camera to FolderRule.Everything), app.store.rules())
        assertEquals(listOf(BackupState.PENDING, BackupState.EXCLUDED), listOf(stateOf(1), stateOf(2)))
        assertFalse(app.status.useMobileData)
        // Answered on the screen before, about the phone: asking again would stop the first backup.
        assertTrue(app.status.withoutLocation)
    }

    @Test
    fun aResetIsOfferedOnlyWhenSomethingDiffersFromANewInstall() {
        val new =
            AppState(
                folders =
                    listOf(
                        Folder(camera, "Camera", "DCIM/Camera", false, 1, 0),
                        Folder(other, "Other", "Pictures/Other", false, 1, 0),
                    ),
                rules = mapOf(camera to FolderRule.Everything),
            )
        assertFalse(Connections.differsFromDefaults(new))
        listOf(
            new.copy(rules = emptyMap()),
            new.copy(rules = new.rules + (other to FolderRule.Since(0))),
            new.copy(defaultRule = FolderRule.Everything),
            new.copy(videos = false),
            new.copy(useMobileData = true),
            new.copy(onlyWhileCharging = true),
            new.copy(minBattery = 30),
            new.copy(waitSeconds = Waiting.DEFAULT_SECONDS + 1),
        ).forEach { assertTrue("$it", Connections.differsFromDefaults(it)) }
    }
}
