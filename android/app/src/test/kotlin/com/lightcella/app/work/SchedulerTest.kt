package com.lightcella.app.work

import android.app.job.JobScheduler
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.lightcella.app.LightcellaApp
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
        Scheduler.next(app, RunOutcome.RETRY_LATER)
        assertEquals(TimeUnit.MINUTES.toMillis(60), queued().initialDelayMillis)
    }

    @Test
    fun photosChangedDuringARunAreSentAtOnceAndTheFlagIsCleared() {
        app.status.changedDuringRun = true
        Scheduler.next(app, RunOutcome.DONE)
        assertEquals(0L, queued().initialDelayMillis)
        assertFalse(app.status.changedDuringRun)
    }
}
