package com.lightcella.app.work

import android.content.Intent
import android.os.BatteryManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.lightcella.app.LightcellaApp
import com.lightcella.app.data.StopReason
import com.lightcella.core.Battery
import com.lightcella.core.FolderRule
import com.lightcella.core.RunOutcome
import com.lightcella.core.RunQueue
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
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
        app.store.setRule(null, FolderRule.Everything)
        RealQueue.start(app)
        Scheduler.unreachable = { fail("unreachable: $it") }
    }

    @After
    fun tearDown() {
        executor.shutdown()
        BackupWorker.run = Backup::run
        RealQueue.stop()
        Scheduler.decided = null
    }

    // The sticky broadcast is what the app reads the battery from: Android sends it, and only a test may.
    @Suppress("DEPRECATION")
    private fun battery(percent: Int) =
        app.sendStickyBroadcast(
            Intent(Intent.ACTION_BATTERY_CHANGED)
                .putExtra(BatteryManager.EXTRA_LEVEL, percent)
                .putExtra(BatteryManager.EXTRA_SCALE, 100)
                .putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_NOT_CHARGING),
        )

    private fun waiting(name: String): List<WorkInfo> = RealQueue.works(app, name).filter { !it.state.isFinished }

    private fun queued(): WorkInfo = waiting("backup").single()

    /** A run through WorkManager, queued with [tags], that has ended and left one run waiting behind it. */
    private fun runToItsEnd(vararg tags: String) {
        val request = OneTimeWorkRequestBuilder<BackupWorker>().apply { tags.forEach(::addTag) }.build()
        WorkManager
            .getInstance(app)
            .enqueueUniqueWork("backup", ExistingWorkPolicy.REPLACE, request)
            .result
            .get()
        RealQueue.await(app, "backup", "the run ended, one waiting behind it") { works ->
            works.any { it.id == request.id && it.state.isFinished } &&
                works.count { it.state == WorkInfo.State.ENQUEUED } == 1
        }
    }

    @Test
    fun aRunThatFindsTheBatteryLowWaitsForTheChargerAtOnce() {
        battery(50)
        BackupWorker.run = { _, _, _ -> throw AssertionError("the run went") }
        runToItsEnd()
        assertTrue(queued().constraints.requiresCharging())
        assertTrue(Scheduler.FOR_CHARGER in queued().tags)
        assertEquals(0L, queued().initialDelayMillis)
        assertEquals(1, waiting("battery-recheck").size)
    }

    /** Android may call the phone charging where the battery does not (a charge limit, a weak port). */
    @Test
    fun aRunQueuedForTheChargerThatStillFindsTheBatteryLowDoesNotStartTheNextAtOnce() {
        battery(50)
        BackupWorker.run = { _, _, _ -> throw AssertionError("the run went") }
        runToItsEnd(Scheduler.FOR_CHARGER)
        assertTrue(queued().constraints.requiresCharging())
        assertEquals(Battery.RECHECK.inWholeMilliseconds, queued().initialDelayMillis)
    }

    @Test
    fun aRunQueuedForTheChargerHasTheLevelReadAgain() {
        battery(95)
        BackupWorker.run = { _, _, _ ->
            battery(50)
            RunOutcome.RETRY_LATER
        }
        runToItsEnd()
        assertTrue(Scheduler.FOR_CHARGER in queued().tags)
        assertEquals(1, waiting("battery-recheck").size)
    }

    /** Over the minimum, the next run is a plain one, and nothing reads the level. */
    @Test
    fun aRunOverTheMinimumQueuesAPlainOne() {
        battery(95)
        BackupWorker.run = { _, _, _ -> RunOutcome.RETRY_LATER }
        runToItsEnd()
        assertFalse(Scheduler.FOR_CHARGER in queued().tags)
        assertEquals(0, waiting("battery-recheck").size)
    }

    /** What [event] answered itself, before the queue is mended after it. */
    private fun answersTo(event: RunQueue.Event): List<List<RunQueue.Effect>> {
        val answers = mutableListOf<List<RunQueue.Effect>>()
        Scheduler.decided = { e, effects -> if (e == event) answers += effects }
        return answers
    }

    /** The reading queued, run by WorkManager: the next is queued behind it, and the run still waits. */
    @Test
    fun aBatteryStillLowKeepsTheRunWaitingAndIsReadAgain() {
        battery(50)
        runToItsEnd()
        val answers = answersTo(RunQueue.Event.RecheckFired)
        val reading = waiting("battery-recheck").single().id
        WorkManagerTestInitHelper.getTestDriver(app)!!.setInitialDelayMet(reading)
        RealQueue.await(app, "battery-recheck", "the reading ran, the next queued") { works ->
            works.any { it.id == reading && it.state.isFinished } &&
                works.count { it.id != reading && it.state == WorkInfo.State.ENQUEUED } == 1
        }
        RealQueue.stop()
        assertEquals(
            listOf(listOf(RunQueue.Effect.ArmRecheck(RunQueue.Mode.BEHIND_RUNNING))),
            answers,
        )
        assertTrue(queued().constraints.requiresCharging())
    }

    /** Charged where the run could not go, then unplugged: it goes without the charger, at the time it had. */
    @Test
    fun aBatteryBackOverTheMinimumLetsTheRunGoWithoutTheCharger() {
        battery(95)
        BackupWorker.run = { _, _, _ ->
            battery(50)
            RunOutcome.RETRY_LATER
        }
        runToItsEnd()
        assertTrue(Scheduler.FOR_CHARGER in queued().tags)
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

    /** The run it read for is gone (a settings change, a Back up now): the reading ends, and so do the next ones. */
    @Test
    fun aReadingWithNothingWaitingEndsTheReadings() {
        battery(50)
        runToItsEnd()
        WorkManager
            .getInstance(app)
            .cancelUniqueWork("backup")
            .result
            .get()
        WorkManager
            .getInstance(app)
            .cancelUniqueWork("battery-recheck")
            .result
            .get()
        val answers = answersTo(RunQueue.Event.RecheckFired)
        val reading = TestWorkerBuilder<BatteryRecheckWorker>(app, executor).build().doWork()
        assertEquals(listOf(listOf(RunQueue.Effect.Ignored("nothing waits for the charger"))), answers)
        assertEquals(
            androidx.work.ListenableWorker.Result
                .success(),
            reading,
        )
        assertEquals(0, waiting("battery-recheck").size)
    }

    /** A photo while a run waits for the charger: the run that replaces it waits too, with one reading of the level. */
    @Test
    fun aRunWaitingForTheChargerReplacedByAPhotoStillWaits() {
        battery(50)
        runToItsEnd()
        val before = queued().id
        Scheduler.backupSoon(app, unscanned = true)
        assertTrue(queued().id != before)
        assertTrue(Scheduler.FOR_CHARGER in queued().tags)
        assertTrue(queued().constraints.requiresCharging())
        assertEquals(1, waiting("battery-recheck").size)
    }

    /** A plain run queued over the minimum and kept as it is under it: nothing reads the level for it (F9). */
    @Test
    fun aKeptPlainRunHasNoReadingOfTheLevel() {
        battery(95)
        BackupWorker.run = { _, _, _ -> RunOutcome.RETRY_LATER }
        runToItsEnd()
        battery(50)
        Scheduler.schedule(app, ExistingWorkPolicy.KEEP)
        assertFalse(Scheduler.FOR_CHARGER in queued().tags)
        assertEquals(0, waiting("battery-recheck").size)
    }

    /** A photo while a run goes, before it holds the lock: it is told to look again, not replaced. */
    @Test
    fun aPhotoWhileARunGoesDoesNotStopIt() {
        battery(95)
        val going = CountDownLatch(1)
        val release = CountDownLatch(1)
        BackupWorker.run = { _, _, _ ->
            going.countDown()
            release.await(10, TimeUnit.SECONDS)
            RunOutcome.DONE
        }
        val request = OneTimeWorkRequestBuilder<BackupWorker>().build()
        WorkManager
            .getInstance(app)
            .enqueueUniqueWork("backup", ExistingWorkPolicy.REPLACE, request)
            .result
            .get()
        RealQueue.await(app, "backup", "the run goes") { going.count == 0L }
        Scheduler.backupSoon(app, unscanned = true)
        assertTrue(app.status.changedDuringRun)
        assertEquals(WorkInfo.State.RUNNING, queued().state)
        assertEquals(request.id, queued().id)
        release.countDown()
        RealQueue.await(app, "backup", "the run ended") { works -> works.none { it.state == WorkInfo.State.RUNNING } }
    }

    /** Back up now's job ends while a run waits for the charger: what follows replaces it, never queues behind it. */
    @Test
    fun backUpNowEndingWhileARunWaitsForTheChargerReplacesIt() {
        battery(50)
        runToItsEnd()
        Scheduler.jobEnded(app, RunOutcome.RETRY_LATER, RunQueue.JobStop.NONE)
        assertEquals(WorkInfo.State.ENQUEUED, queued().state)
        assertTrue(Scheduler.FOR_CHARGER in queued().tags)
        assertEquals(TimeUnit.MINUTES.toMillis(60), queued().initialDelayMillis)
        assertEquals(1, waiting("battery-recheck").size)
    }

    @Test
    fun backUpNowStoppedUnderTheMinimumLeavesOneRunForTheCharger() {
        battery(50)
        runToItsEnd()
        Scheduler.jobEnded(app, RunOutcome.STOPPED, RunQueue.JobStop.USER)
        assertTrue(Scheduler.FOR_CHARGER in queued().tags)
        assertEquals(TimeUnit.MINUTES.toMillis(60), queued().initialDelayMillis)
        Scheduler.jobEnded(app, RunOutcome.STOPPED, RunQueue.JobStop.SYSTEM)
        assertTrue(Scheduler.FOR_CHARGER in queued().tags)
        assertEquals(0L, queued().initialDelayMillis)
        assertEquals(1, waiting("battery-recheck").size)
    }

    /** Below Android 14, Back up now is a run of the queue: it goes whatever the battery. */
    @Test
    @Config(sdk = [33])
    fun backUpNowIgnoresTheMinimum() {
        battery(50)
        runToItsEnd()
        Scheduler.backupNow(app)
        assertFalse(queued().constraints.requiresCharging())
        assertTrue(Scheduler.MANUAL in queued().tags)
    }

    @Test
    fun theMinimumTurnedOffLetsTheRunWaitingGoAtTheTimeItHad() {
        battery(50)
        runToItsEnd()
        val waiting = queued().id
        app.status.minBattery = 0
        Scheduler.restart(app, minimum = true)
        assertEquals(waiting, queued().id)
        assertFalse(queued().constraints.requiresCharging())
        assertFalse(Scheduler.FOR_CHARGER in queued().tags)
    }

    @Test
    fun theMinimumRaisedOverTheLevelHoldsTheRunWaiting() {
        battery(60)
        app.status.minBattery = 50
        BackupWorker.run = { _, _, _ -> RunOutcome.RETRY_LATER }
        runToItsEnd()
        assertFalse(Scheduler.FOR_CHARGER in queued().tags)
        app.status.minBattery = 80
        Scheduler.restart(app, minimum = true)
        assertTrue(Scheduler.FOR_CHARGER in queued().tags)
        assertEquals(1, waiting("battery-recheck").size)
    }

    @Test
    fun anotherSettingKeepsTheRunWaitingForTheCharger() {
        battery(50)
        runToItsEnd()
        app.status.useMobileData = true
        Scheduler.restart(app)
        assertTrue(Scheduler.FOR_CHARGER in queued().tags)
        assertEquals(1, waiting("battery-recheck").size)
    }

    /** A pause drops the run and its readings of the level; a resume queues a run that waits again. */
    @Test
    fun aPauseStopsTheReadingsAndAResumeWaitsAgain() {
        battery(50)
        runToItsEnd()
        Scheduler.pause(app)
        assertEquals(0, waiting("backup").size)
        assertEquals(0, waiting("battery-recheck").size)
        Scheduler.resume(app)
        assertTrue(Scheduler.FOR_CHARGER in queued().tags)
        assertEquals(1, waiting("battery-recheck").size)
    }

    @Test
    fun disconnectingStopsTheReadings() {
        battery(50)
        runToItsEnd()
        Scheduler.disarm(app)
        assertEquals(0, waiting("backup").size)
        assertEquals(0, waiting("battery-recheck").size)
    }

    /**
     * A run waiting with another behind it (Android stopped it after its end queued the next, F7): WorkManager would
     * fail them as one. One run in its place, waiting for the charger as the battery says.
     */
    @Test
    fun aChainBackInTheQueueIsBroughtBackToOneRun() {
        battery(50)
        val work = WorkManager.getInstance(app)
        val later = OneTimeWorkRequestBuilder<BackupWorker>().setInitialDelay(1, TimeUnit.HOURS)
        work.enqueueUniqueWork("backup", ExistingWorkPolicy.REPLACE, later.build()).result.get()
        work.enqueueUniqueWork("backup", ExistingWorkPolicy.APPEND_OR_REPLACE, later.build()).result.get()
        assertEquals(
            setOf(WorkInfo.State.BLOCKED, WorkInfo.State.ENQUEUED),
            waiting("backup").map { it.state }.toSet(),
        )
        Scheduler.reconcile(app)
        assertEquals(WorkInfo.State.ENQUEUED, queued().state)
        assertTrue(Scheduler.FOR_CHARGER in queued().tags)
        assertEquals(1, waiting("battery-recheck").size)
    }

    /** A reading of the level for a run that no longer waits for the charger is dropped. */
    @Test
    fun aReadingWithNoRunWaitingForTheChargerIsDropped() {
        battery(50)
        runToItsEnd()
        battery(95)
        app.status.minBattery = 0
        Scheduler.restart(app, minimum = true)
        assertFalse(Scheduler.FOR_CHARGER in queued().tags)
        assertEquals(0, waiting("battery-recheck").size)
    }

    /** A run held under the minimum keeps waiting while the level comes back by a point or two, and goes well over. */
    @Test
    fun aLevelComingBackJustOverTheMinimumKeepsTheRunWaiting() {
        battery(79)
        runToItsEnd()
        for (level in listOf(80, 84)) {
            battery(level)
            TestWorkerBuilder<BatteryRecheckWorker>(app, executor).build().doWork()
            assertTrue("at $level", Scheduler.FOR_CHARGER in queued().tags)
        }
        // A photo meanwhile: the run in its place waits too.
        Scheduler.backupSoon(app, unscanned = true)
        assertTrue(Scheduler.FOR_CHARGER in queued().tags)
        battery(80 + Battery.MARGIN)
        TestWorkerBuilder<BatteryRecheckWorker>(app, executor).build().doWork()
        assertFalse(Scheduler.FOR_CHARGER in queued().tags)
    }

    /** In the band, a new run goes: only one held back waits for more. */
    @Test
    fun aNewRunInTheBandGoes() {
        battery(82)
        BackupWorker.run = { _, _, _ -> RunOutcome.RETRY_LATER }
        runToItsEnd()
        assertFalse(Scheduler.FOR_CHARGER in queued().tags)
    }

    /** A charge limit in the band: the phone on its charger never reaches the margin, and the run held goes there. */
    @Test
    fun aRunForTheChargerGoesAtTheMinimumOnTheCharger() {
        battery(80)
        var went = false
        BackupWorker.run = { _, _, _ ->
            went = true
            RunOutcome.RETRY_LATER
        }
        runToItsEnd(Scheduler.FOR_CHARGER)
        assertTrue(went)
        assertFalse(Scheduler.FOR_CHARGER in queued().tags)
    }

    /** U9: the minimum lowered so that the level is now in the band lets the run held under the old one go. */
    @Test
    fun theMinimumLoweredIntoTheBandLetsTheRunGo() {
        battery(50)
        runToItsEnd()
        app.status.minBattery = 48
        Scheduler.restart(app, minimum = true)
        assertFalse(Scheduler.FOR_CHARGER in queued().tags)
        assertEquals(0, waiting("battery-recheck").size)
    }

    /** The run going stops when the battery falls under the minimum, not when it falls into the band. */
    @Test
    fun aRunGoingStopsUnderTheMinimumOnly() {
        battery(95)
        val stopped = LinkedBlockingQueue<Boolean>()
        val going = CountDownLatch(1)
        val release = CountDownLatch(1)
        BackupWorker.run = { _, _, signal ->
            going.countDown()
            while (!signal.stopped) if (release.await(10, TimeUnit.MILLISECONDS)) break
            stopped.put(signal.stopped)
            if (signal.stopped) RunOutcome.STOPPED else RunOutcome.DONE
        }
        val request = OneTimeWorkRequestBuilder<BackupWorker>().build()
        WorkManager
            .getInstance(app)
            .enqueueUniqueWork("backup", ExistingWorkPolicy.REPLACE, request)
            .result
            .get()
        RealQueue.await(app, "backup", "the run goes") { going.count == 0L }
        battery(82)
        // The level reaches the run's watcher on the main looper: once it has run, the run would have been stopped.
        shadowOf(Looper.getMainLooper()).idle()
        release.countDown()
        RealQueue.await(app, "backup", "the run ended") { works ->
            works.any {
                it.id == request.id &&
                    it.state.isFinished
            }
        }
        assertEquals(false, stopped.take())
    }

    @Test
    fun aRunGoingStopsForTheBatteryAndWaitsForTheCharger() {
        battery(95)
        val going = CountDownLatch(1)
        BackupWorker.run = { _, _, signal ->
            going.countDown()
            val until = System.currentTimeMillis() + 5_000
            while (!signal.stopped && System.currentTimeMillis() < until) Thread.sleep(10)
            if (signal.stopped) RunOutcome.STOPPED else RunOutcome.DONE
        }
        val request = OneTimeWorkRequestBuilder<BackupWorker>().build()
        WorkManager
            .getInstance(app)
            .enqueueUniqueWork("backup", ExistingWorkPolicy.REPLACE, request)
            .result
            .get()
        RealQueue.await(app, "backup", "the run goes") { going.count == 0L }
        battery(79)
        RealQueue.await(app, "backup", "the run stopped, one waiting for the charger") { works ->
            works.any { it.id == request.id && it.state.isFinished } &&
                works.any { it.state == WorkInfo.State.ENQUEUED }
        }
        assertTrue(Scheduler.FOR_CHARGER in queued().tags)
        assertEquals(StopReason.BATTERY, app.status.lastStopReason)
    }
}
