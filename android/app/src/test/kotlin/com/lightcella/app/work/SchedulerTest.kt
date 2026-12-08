package com.lightcella.app.work

import android.app.job.JobScheduler
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.lightcella.app.LightcellaApp
import com.lightcella.core.BackupRecord
import com.lightcella.core.FolderRule
import com.lightcella.core.RunOutcome
import com.lightcella.core.RunQueue
import com.lightcella.core.ScanPosition
import com.lightcella.core.ScannedMedia
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class SchedulerTest {
    private val app = ApplicationProvider.getApplicationContext<LightcellaApp>()

    @Before
    fun setUp() {
        app.status.setupDone = true
        WorkManagerTestInitHelper.initializeTestWorkManager(
            app,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
    }

    private fun queued(): WorkInfo =
        WorkManager
            .getInstance(app)
            .getWorkInfosForUniqueWork("backup")
            .get()
            .single { !it.state.isFinished }

    /** Below Android 14, Back up now is a run of the queue: a new photo must not put it behind the hourly one. */
    @Test
    @Config(sdk = [33])
    fun belowAndroid14ANewPhotoKeepsBackUpNowWaiting() {
        Scheduler.backupNow(app)
        assertFalse(queued().constraints.requiresBatteryNotLow())
        Scheduler.backupSoon(app)
        assertFalse(queued().constraints.requiresBatteryNotLow())
        assertEquals(0L, queued().initialDelayMillis)
    }

    @Test
    fun aSettingsChangeKeepsBackUpNowAUserJob() {
        app.status.useMobileData = false
        Scheduler.backupNow(app)
        assertTrue(app.status.startByJob)
        app.status.useMobileData = true
        Scheduler.restart(app)
        val jobs = app.getSystemService(JobScheduler::class.java).allPendingJobs
        assertEquals(1, jobs.size)
        assertTrue(jobs.single().isUserInitiated)
        assertTrue(app.status.startRequested)
    }

    @Test
    fun aRunThatLeavesFilesWaitingIsFollowedInAnHour() {
        Scheduler.jobEnded(app, RunOutcome.RETRY_LATER, RunQueue.JobStop.NONE)
        assertEquals(TimeUnit.MINUTES.toMillis(60), queued().initialDelayMillis)
    }

    @Test
    fun photosChangedDuringARunAreSentAtOnceAndTheFlagIsCleared() {
        pending(1, nowSeconds - 3600)
        app.status.changedDuringRun = true
        Scheduler.jobEnded(app, RunOutcome.DONE, RunQueue.JobStop.NONE)
        assertEquals(0L, queued().initialDelayMillis)
        assertFalse(app.status.changedDuringRun)
    }

    private fun pending(
        id: Long,
        mtime: Long,
        seen: Long = mtime,
    ) = app.store.saveScan(
        listOf(
            BackupRecord(
                ScannedMedia(id, "external_primary", 1, "Camera", false, "IMG_$id.jpg", mtime, id, id, 10),
                firstSeenAt = seen,
            ),
        ),
        emptyList(),
        ScanPosition("v", 1, 0),
        emptyMap(),
    )

    private val nowSeconds get() = System.currentTimeMillis() / 1000

    @Before
    fun everythingIsBackedUpFromNow() = app.store.setRule(null, FolderRule.Everything)

    @Test
    fun aPhotoModifiedJustNowIsQueuedForWhenItHasWaited() {
        pending(1, nowSeconds)
        Scheduler.backupSoon(app)
        val delay = queued().initialDelayMillis
        assertTrue(delay in TimeUnit.MINUTES.toMillis(14)..TimeUnit.MINUTES.toMillis(15))
    }

    @Test
    fun aPhotoThatHasWaitedEnoughIsQueuedAtOnce() {
        pending(1, nowSeconds - 3600)
        Scheduler.backupSoon(app)
        assertEquals(0L, queued().initialDelayMillis)
    }

    @Test
    fun aReadyPhotoIsNotHeldBehindAFarOffRun() {
        pending(1, nowSeconds)
        Scheduler.backupSoon(app)
        pending(2, nowSeconds - 3600)
        Scheduler.backupSoon(app)
        assertEquals(0L, queued().initialDelayMillis)
    }

    @Test
    fun nothingIsQueuedWhenNothingIsWaiting() {
        Scheduler.backupSoon(app)
        val works = WorkManager.getInstance(app).getWorkInfosForUniqueWork("backup").get()
        assertTrue(works.none { !it.state.isFinished })
    }

    @Test
    fun aRunThatEndsWithPhotosStillWaitingIsFollowedWhenTheFirstHasWaited() {
        pending(1, nowSeconds - 14 * 60)
        Scheduler.jobEnded(app, RunOutcome.DONE, RunQueue.JobStop.NONE)
        val delay = queued().initialDelayMillis
        assertTrue(delay in 0..TimeUnit.MINUTES.toMillis(1))
    }

    @Test
    fun aKeepAliveQueuesTheRunALostStopTookButNeverReplacesOne() {
        pending(1, nowSeconds - 3600)
        Scheduler.schedule(app, ExistingWorkPolicy.KEEP)
        assertEquals(0L, queued().initialDelayMillis)
    }

    @Test
    fun aRunAlreadyQueuedStaysWhenAKeepAliveLooks() {
        pending(1, nowSeconds)
        Scheduler.backupSoon(app)
        pending(2, nowSeconds - 3600)
        Scheduler.schedule(app, ExistingWorkPolicy.KEEP)
        assertTrue(queued().initialDelayMillis > TimeUnit.MINUTES.toMillis(14))
    }

    @Test
    fun backUpNowSendsWhatIsOnThePhoneButNotWhatComesAfter() {
        pending(1, nowSeconds - 60)
        Scheduler.backupNow(app)
        pending(2, nowSeconds + 5)
        val waiting = app.status.waiting
        val pending = app.store.pending(waiting.readyAt(nowSeconds))
        assertEquals(1, pending.ready)
        assertTrue(pending.firstToRipen != null)
    }

    @Test
    fun leftoversAreRetriedInAnHourNotAtOnce() {
        // The run that left it took what was ready at its start.
        app.status.lastRunReadyAt = nowSeconds - 900
        app.status.lastRunAt = app.status.lastRunReadyAt
        pending(1, nowSeconds - 3600)
        Scheduler.jobEnded(app, RunOutcome.RETRY_LATER, RunQueue.JobStop.NONE)
        assertEquals(TimeUnit.MINUTES.toMillis(60), queued().initialDelayMillis)
    }

    @Test
    fun aPhotoThatBecameReadyDuringARunThatMustBeRetriedIsNotHeldForTheHour() {
        // Left over: ready when the run began. The other was still waiting then and has waited enough since.
        app.status.lastRunReadyAt = nowSeconds - 1500
        app.status.lastRunAt = app.status.lastRunReadyAt
        pending(1, nowSeconds - 3600)
        pending(2, nowSeconds - 1000)
        Scheduler.jobEnded(app, RunOutcome.RETRY_LATER, RunQueue.JobStop.NONE)
        assertEquals(0L, queued().initialDelayMillis)
    }

    @Test
    fun aNewPhotoDoesNotPushBackTheRetryOwedForWhatAnEarlierRunLeft() {
        app.status.waitSeconds = 24 * 3600
        app.status.lastRunReadyAt = nowSeconds - 3600
        app.status.lastRunAt = app.status.lastRunReadyAt
        pending(1, nowSeconds - 3 * 24 * 3600)
        Scheduler.jobEnded(app, RunOutcome.RETRY_LATER, RunQueue.JobStop.NONE)
        assertEquals(TimeUnit.MINUTES.toMillis(60), queued().initialDelayMillis)
        pending(2, nowSeconds)
        Scheduler.backupSoon(app)
        assertTrue(queued().initialDelayMillis <= TimeUnit.MINUTES.toMillis(60))
    }

    @Test
    fun aReadyPhotoCopiedInWithAnOldDateAfterARunIsSentAtOnce() {
        app.status.lastRunReadyAt = nowSeconds - 900
        app.status.lastRunAt = nowSeconds - 900
        // Dated long ago, first seen just now: nothing ripens, yet it is new.
        pending(1, nowSeconds - 3600, seen = nowSeconds)
        Scheduler.backupSoon(app)
        assertEquals(0L, queued().initialDelayMillis)
    }

    @Test
    fun aPhotoStillWaitingComesBeforeTheHourlyRetry() {
        app.status.lastRunReadyAt = nowSeconds - 900
        app.status.lastRunAt = app.status.lastRunReadyAt
        pending(1, nowSeconds - 3600)
        pending(2, nowSeconds - 14 * 60)
        Scheduler.jobEnded(app, RunOutcome.RETRY_LATER, RunQueue.JobStop.NONE)
        assertTrue(queued().initialDelayMillis <= TimeUnit.MINUTES.toMillis(1))
    }

    @Test
    fun aPhotoThatChangedDuringARunWaitsLikeAnyOther() {
        pending(1, nowSeconds)
        app.status.changedDuringRun = true
        Scheduler.jobEnded(app, RunOutcome.DONE, RunQueue.JobStop.NONE)
        assertTrue(queued().initialDelayMillis > TimeUnit.MINUTES.toMillis(14))
    }

    @Test
    fun theRunQueuedForAPhotoDeletedMeanwhileIsCancelled() {
        pending(1, nowSeconds)
        Scheduler.backupSoon(app)
        app.store.remove(listOf(1L))
        Scheduler.backupSoon(app)
        val works = WorkManager.getInstance(app).getWorkInfosForUniqueWork("backup").get()
        assertTrue(works.none { !it.state.isFinished })
    }

    @Test
    fun aShorterWaitBringsTheQueuedRunForward() {
        pending(1, nowSeconds)
        Scheduler.backupSoon(app)
        assertTrue(queued().initialDelayMillis > TimeUnit.MINUTES.toMillis(14))
        app.status.waitSeconds = 60
        Scheduler.schedule(app, ExistingWorkPolicy.REPLACE)
        assertTrue(queued().initialDelayMillis <= TimeUnit.MINUTES.toMillis(1))
    }

    @Test
    fun aNewPhotoThatMustWaitDoesNotBringAnOwedRetryToNow() {
        pending(1, nowSeconds - 3600)
        app.status.lastRunReadyAt = app.status.waiting.readyAt(nowSeconds)
        app.status.lastRunAt = app.status.lastRunReadyAt
        Scheduler.jobEnded(app, RunOutcome.RETRY_LATER, RunQueue.JobStop.NONE)
        pending(2, nowSeconds)
        Scheduler.backupSoon(app)
        assertTrue(queued().initialDelayMillis > TimeUnit.MINUTES.toMillis(14))
    }

    @Test
    fun aRetryOwedForAProblemSurvivesATriggerWithNothingPending() {
        app.status.keystoreFailures = 1
        Scheduler.jobEnded(app, RunOutcome.RETRY_LATER, RunQueue.JobStop.NONE)
        Scheduler.backupSoon(app)
        assertEquals(TimeUnit.MINUTES.toMillis(60), queued().initialDelayMillis)
    }
}
