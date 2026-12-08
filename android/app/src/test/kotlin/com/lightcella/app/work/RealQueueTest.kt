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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Runs through WorkManager's own queue: what a run queues behind itself, and what becomes of it. */
@RunWith(RobolectricTestRunner::class)
class RealQueueTest {
    private val app = ApplicationProvider.getApplicationContext<LightcellaApp>()

    @Before
    fun setUp() {
        app.status.setupDone = true
        app.store.setRule(null, FolderRule.Everything)
        RealQueue.start(app)
    }

    @After
    fun tearDown() {
        BackupWorker.run = Backup::run
        RealQueue.stop()
    }

    private fun startRun() =
        WorkManager
            .getInstance(app)
            .enqueueUniqueWork("backup", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<BackupWorker>().build())
            .result
            .get()

    @Test
    fun theRunAfterOneIsQueuedBehindItWhileItGoesAndWaitsForItsTimeOnceItIsDone() {
        val going = CountDownLatch(1)
        val release = CountDownLatch(1)
        BackupWorker.run = { _, _, _ ->
            going.countDown()
            release.await(10, TimeUnit.SECONDS)
            RunOutcome.RETRY_LATER
        }
        startRun()
        // WorkManager starts a worker from the main looper, which only a test lets run.
        RealQueue.await(app, "backup", "the run goes") { going.count == 0L }
        release.countDown()
        RealQueue.await(app, "backup", "the hourly retry follows the run") { works ->
            works.any { it.state == WorkInfo.State.SUCCEEDED } && works.any { it.state == WorkInfo.State.ENQUEUED }
        }
        val next = RealQueue.works(app, "backup").single { it.state == WorkInfo.State.ENQUEUED }
        assertEquals(TimeUnit.MINUTES.toMillis(60), next.initialDelayMillis)
    }

    /** A bug in a run must not leave nothing queued: the retry would wait for the next photo or the weekly job. */
    @Test
    fun aRunThatThrowsLeavesItsRetryQueued() {
        BackupWorker.run = { _, _, _ -> throw IllegalStateException("a bug") }
        startRun()
        RealQueue.await(app, "backup", "the run that threw is over") { works ->
            works.any { it.state.isFinished } &&
                works.none { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.BLOCKED }
        }
        val waiting = RealQueue.works(app, "backup").filter { it.state == WorkInfo.State.ENQUEUED }
        assertEquals(listOf(TimeUnit.MINUTES.toMillis(60)), waiting.map { it.initialDelayMillis })
    }
}
