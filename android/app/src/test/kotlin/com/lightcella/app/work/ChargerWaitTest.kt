package com.lightcella.app.work

import android.content.Intent
import android.os.BatteryManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.lightcella.app.LightcellaApp
import com.lightcella.core.Battery
import com.lightcella.core.RunOutcome
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** A run that waits for the charger because the battery is under the user's minimum. */
@RunWith(RobolectricTestRunner::class)
class ChargerWaitTest {
    private val app = ApplicationProvider.getApplicationContext<LightcellaApp>()
    private val executor = Executors.newSingleThreadExecutor()

    @Before
    fun setUp() {
        app.status.setupDone = true
        app.status.minBattery = 80
        WorkManagerTestInitHelper.initializeTestWorkManager(
            app,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
    }

    @After
    fun tearDown() = executor.shutdown()

    // The sticky broadcast is what the app reads the battery from: Android sends it, and only a test may.
    @Suppress("DEPRECATION")
    private fun battery(percent: Int) =
        app.sendStickyBroadcast(
            Intent(Intent.ACTION_BATTERY_CHANGED)
                .putExtra(BatteryManager.EXTRA_LEVEL, percent)
                .putExtra(BatteryManager.EXTRA_SCALE, 100)
                .putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_NOT_CHARGING),
        )

    private fun waiting(name: String): List<WorkInfo> =
        WorkManager
            .getInstance(app)
            .getWorkInfosForUniqueWork(name)
            .get()
            .filter { !it.state.isFinished }

    private fun queued(): WorkInfo = waiting("backup").single()

    private fun backupWorker(vararg tags: String) =
        TestWorkerBuilder<BackupWorker>(app, executor).setTags(tags.toList()).build()

    @Test
    fun aRunThatFindsTheBatteryLowWaitsForTheChargerAtOnce() {
        battery(50)
        backupWorker().doWork()
        assertTrue(queued().constraints.requiresCharging())
        assertEquals(0L, queued().initialDelayMillis)
    }

    /** Android may call the phone charging where the battery does not (a charge limit, a weak port). */
    @Test
    fun aRunQueuedForTheChargerThatStillFindsTheBatteryLowDoesNotStartTheNextAtOnce() {
        battery(50)
        backupWorker(Scheduler.FOR_CHARGER).doWork()
        assertTrue(queued().constraints.requiresCharging())
        assertEquals(Battery.RECHECK.inWholeMilliseconds, queued().initialDelayMillis)
    }

    @Test
    fun aRunQueuedForTheChargerHasTheLevelReadAgain() {
        battery(50)
        Scheduler.next(app, RunOutcome.RETRY_LATER)
        assertTrue(Scheduler.FOR_CHARGER in queued().tags)
        assertEquals(1, waiting("battery-recheck").size)
    }

    @Test
    fun aBatteryStillLowKeepsTheRunWaitingAndIsReadAgain() {
        battery(50)
        Scheduler.waitForCharger(app, forCharger = false)
        // The worker below stands for the one queued, which is no longer waiting once it runs.
        WorkManager
            .getInstance(app)
            .cancelUniqueWork("battery-recheck")
            .result
            .get()
        TestWorkerBuilder<BatteryRecheckWorker>(app, executor).build().doWork()
        assertTrue(queued().constraints.requiresCharging())
        assertEquals(1, waiting("battery-recheck").size)
    }

    /** Charged where the run could not go, then unplugged: it goes without the charger, at the time it had. */
    @Test
    fun aBatteryBackOverTheMinimumLetsTheRunGoWithoutTheCharger() {
        battery(50)
        Scheduler.next(app, RunOutcome.RETRY_LATER)
        val waiting = queued().id
        battery(95)
        TestWorkerBuilder<BatteryRecheckWorker>(app, executor).build().doWork()
        // Updated, not replaced: a run that started meanwhile is not stopped.
        assertEquals(waiting, queued().id)
        assertFalse(queued().constraints.requiresCharging())
        assertFalse(Scheduler.FOR_CHARGER in queued().tags)
        val delay = queued().initialDelayMillis
        assertTrue(delay in TimeUnit.MINUTES.toMillis(59)..TimeUnit.MINUTES.toMillis(60))
    }
}
