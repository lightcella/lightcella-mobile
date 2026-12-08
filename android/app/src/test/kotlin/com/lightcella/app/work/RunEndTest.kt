package com.lightcella.app.work

import androidx.test.core.app.ApplicationProvider
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.lightcella.app.LightcellaApp
import com.lightcella.core.FolderRule
import com.lightcella.core.RunOutcome
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A change that comes while a run ends, after it looked: the next run looks at it. */
@RunWith(RobolectricTestRunner::class)
class RunEndTest {
    private val app = ApplicationProvider.getApplicationContext<LightcellaApp>()

    @Before
    fun setUp() {
        app.status.setupDone = true
        app.status.minBattery = 0
        app.store.setRule(null, FolderRule.Everything)
        RealQueue.start(app)
        Scheduler.unreachable = { fail("unreachable: $it") }
        BackupWorker.run = { _, _, _ -> RunOutcome.DONE }
    }

    @After
    fun tearDown() {
        Scheduler.endsAt = null
        BackupWorker.run = Backup::run
        RealQueue.stop()
    }

    /** Runs one backup through WorkManager, with a photo coming at [at], and gives what is queued after it. */
    private fun aPhotoAt(at: Scheduler.RunEnd): List<WorkInfo> {
        var came = false
        Scheduler.endsAt = {
            if (it == at && !came) {
                came = true
                Scheduler.backupSoon(app, unscanned = true)
            }
        }
        val request = OneTimeWorkRequestBuilder<BackupWorker>().build()
        WorkManager
            .getInstance(app)
            .enqueueUniqueWork("backup", ExistingWorkPolicy.REPLACE, request)
            .result
            .get()
        RealQueue.await(app, "backup", "the run ended") { works ->
            works.none { it.id == request.id && !it.state.isFinished }
        }
        RealQueue.stop()
        return RealQueue.works(app, "backup").filter { it.id != request.id && !it.state.isFinished }
    }

    @Test
    fun aPhotoAfterTheEndScanQueuesARunAtOnce() {
        val next = aPhotoAt(Scheduler.RunEnd.SCANNED)
        assertEquals(1, next.size)
        assertEquals(0L, next.single().initialDelayMillis)
    }

    @Test
    fun aPhotoAfterTheRunAnsweredQueuesARunAtOnce() {
        val next = aPhotoAt(Scheduler.RunEnd.ANSWERED)
        assertEquals(1, next.size)
        assertEquals(0L, next.single().initialDelayMillis)
    }
}
