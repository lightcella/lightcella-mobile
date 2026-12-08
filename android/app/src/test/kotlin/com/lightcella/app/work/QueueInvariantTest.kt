package com.lightcella.app.work

import android.content.Intent
import android.os.BatteryManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkInfo
import androidx.work.testing.WorkManagerTestInitHelper
import com.lightcella.app.LightcellaApp
import com.lightcella.core.BackupRecord
import com.lightcella.core.FolderRule
import com.lightcella.core.RunOutcome
import com.lightcella.core.RunQueue
import com.lightcella.core.ScanPosition
import com.lightcella.core.ScannedMedia
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Random sequences of what happens to the queue (photos, settings, pauses, the battery, runs that start and end, Back
 * up now's job, readings of the level, the app killed in the middle of a change and started again), on WorkManager's
 * own threads. After each, the queue is in order: at most one run waits, and the level is read while, and only while,
 * one waits for the charger. The seed is in the failure.
 */
@RunWith(RobolectricTestRunner::class)
class QueueInvariantTest {
    private val app = ApplicationProvider.getApplicationContext<LightcellaApp>()

    /** The run going, held until the test ends it: the outcome it ends with, or null when stopped. */
    private val ends = LinkedBlockingQueue<RunOutcome>()

    @Volatile
    private var going: StopSignal? = null

    /** How many runs went, and were ended by the test: a sequence that never starts one tests little. */
    @Volatile
    private var started = 0
    private var ended = 0
    private var readings = 0

    @Before
    fun setUp() {
        app.status.setupDone = true
        app.status.minBattery = 80
        app.store.setRule(null, FolderRule.Everything)
        val now = System.currentTimeMillis() / 1000
        // Photos that have waited enough: there is always something for a run to do.
        app.store.saveScan(
            (1L..3L).map {
                BackupRecord(
                    ScannedMedia(it, "external_primary", 1, "Camera", false, "IMG_$it.jpg", now - 3600, it, it, 10),
                    now - 3600,
                )
            },
            emptyList(),
            ScanPosition("v", 1, 0),
            emptyMap(),
        )
        RealQueue.start(app)
        Scheduler.unreachable = { fail("unreachable: $it") }
        BackupWorker.run = { _, _, signal ->
            going = signal
            started++
            try {
                var outcome: RunOutcome? = null
                while (outcome == null && !signal.stopped) outcome = ends.poll(10, TimeUnit.MILLISECONDS)
                outcome ?: RunOutcome.STOPPED
            } finally {
                going = null
            }
        }
    }

    @After
    fun tearDown() {
        Scheduler.cutShort = null
        going?.stop()
        BackupWorker.run = Backup::run
        RealQueue.stop()
    }

    @Suppress("DEPRECATION")
    private fun battery(
        percent: Int,
        charging: Boolean = false,
    ) = app.sendStickyBroadcast(
        Intent(Intent.ACTION_BATTERY_CHANGED)
            .putExtra(BatteryManager.EXTRA_LEVEL, percent)
            .putExtra(BatteryManager.EXTRA_SCALE, 100)
            .putExtra(
                BatteryManager.EXTRA_STATUS,
                if (charging) BatteryManager.BATTERY_STATUS_CHARGING else BatteryManager.BATTERY_STATUS_NOT_CHARGING,
            ),
    )

    private fun backup() = RealQueue.works(app, "backup")

    /** Lets what is under way end: a worker past its start is held in its run, or done; nothing left on the thread. */
    private fun settle() {
        val until = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            QueueThread.run {}
            val running = backup().count { it.state == WorkInfo.State.RUNNING }
            val held = going?.let { !it.stopped } == true
            // An end no run will take is dropped; one a run is still to take is waited for.
            if (running == 0 && going == null) ends.clear()
            if (ends.isEmpty() && ((running == 0 && going == null) || (running == 1 && held))) {
                QueueThread.run {}
                return
            }
            Thread.sleep(10)
        }
        fail("the queue did not settle: ${backup().map { "${it.state} ${it.tags.filterNot { t -> '.' in t }}" }}")
    }

    /** Starts the run waiting, as Android would once its time and its constraints come. */
    private fun startTheRunWaiting() {
        val waiting = backup().singleOrNull { it.state == WorkInfo.State.ENQUEUED } ?: return
        val driver = WorkManagerTestInitHelper.getTestDriver(app)!!
        driver.setInitialDelayMet(waiting.id)
        driver.setAllConstraintsMet(waiting.id)
        val until = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            val now = backup().singleOrNull { it.id == waiting.id }
            if (now == null || now.state != WorkInfo.State.ENQUEUED ||
                now.runAttemptCount > waiting.runAttemptCount
            ) {
                return
            }
            Thread.sleep(10)
        }
        fail("the run waiting did not start: ${backup().map { "${it.state} ${it.tags.filterNot { t -> '.' in t }}" }}")
    }

    private fun userAct(
        random: Random,
        which: Int = random.nextInt(7),
    ) {
        when (which) {
            0 -> {
                Scheduler.backupSoon(app, unscanned = true)
            }

            1 -> {
                Scheduler.schedule(app, androidx.work.ExistingWorkPolicy.KEEP)
            }

            2 -> {
                Scheduler.schedule(app, androidx.work.ExistingWorkPolicy.REPLACE)
            }

            3 -> {
                Scheduler.restart(app)
            }

            4 -> {
                app.status.minBattery = if (app.status.minBattery == 0) 80 else 0
                Scheduler.restart(app, minimum = true)
            }

            5 -> {
                Scheduler.pause(app)
            }

            else -> {
                Scheduler.resume(app)
            }
        }
    }

    private fun step(random: Random): String {
        when (val event = random.nextInt(16)) {
            in 0..6 -> {
                userAct(random, event)
                return "act $event"
            }

            7 -> {
                val level = listOf(50, 79, 80, 84, 85, 95).random(random)
                val charging = random.nextInt(4) == 0
                battery(level, charging)
                return "battery $level${if (charging) " charging" else ""}"
            }

            8 -> {
                // The reading armed, run by WorkManager as at its time; with none, one as a late one would. Not while a
                // run is held: WorkManager's one thread here is that run's.
                val armed =
                    RealQueue.works(app, "battery-recheck").singleOrNull { it.state == WorkInfo.State.ENQUEUED }
                if (armed == null || going != null) {
                    Scheduler.recheckFired(app)
                    return "late reading"
                }
                WorkManagerTestInitHelper.getTestDriver(app)!!.setInitialDelayMet(armed.id)
                RealQueue.await(app, "battery-recheck", "the reading ran") { works ->
                    works.none { it.id == armed.id && !it.state.isFinished }
                }
                readings++
                return "reading"
            }

            9, 10, 11 -> {
                startTheRunWaiting()
                return "start"
            }

            12, 13 -> {
                if (going == null) return "no run to end"
                ended++
                val outcome = listOf(RunOutcome.DONE, RunOutcome.RETRY_LATER, RunOutcome.BUSY).random(random)
                ends.put(outcome)
                return "end $outcome"
            }

            else -> {
                // Killed in the middle of a change, started again.
                val at = random.nextInt(4)
                Scheduler.cutShort = { _, done -> done == at }
                try {
                    userAct(random)
                } catch (_: Scheduler.CutShort) {
                } finally {
                    Scheduler.cutShort = null
                }
                Scheduler.arm(app)
                return "killed before effect $at, started again"
            }
        }
    }

    private fun check(where: () -> String) {
        // Read on the queue thread, as a change is never half done there.
        val queue = QueueThread.run { Scheduler.observe(app) }
        val head = queue.head
        val held = queue.held

        fun require(
            what: String,
            holds: Boolean,
        ) = assertTrue("$what; $queue; ${where()}", holds)
        require("at most one run behind a run going", queue.tail.size <= 1)
        require("nothing behind a run that waits", head?.running == true || queue.tail.isEmpty())
        if (app.status.paused) {
            require("paused, nothing waits", head == null)
            require("paused, nothing reads the level", !queue.recheck.pending)
        }
        require(
            "a run waiting for the charger has the level read",
            !held || queue.recheck.pending || queue.recheck.running,
        )
        require(
            "the level is read only for a run waiting for the charger",
            !queue.recheck.pending || held || head?.running == true,
        )
        if (head?.kind == RunQueue.Kind.FOR_CHARGER && head.running) require("one run waits", queue.tail.size <= 1)
    }

    @Test
    fun theQueueStaysInOrderWhateverHappens() {
        for (seed in 1..20) {
            val random = Random(seed)
            val log = mutableListOf<String>()
            battery(95)
            app.status.minBattery = 80
            app.status.paused = false
            ends.clear()
            for (i in 1..40) {
                log += step(random)
                settle()
                check { "seed $seed after ${log.joinToString(", ")}" }
            }
            // The next seed starts from an empty queue.
            going?.stop()
            Scheduler.pause(app)
            settle()
        }
        assertTrue("runs went: $started, ended: $ended", started > 20 && ended > 10)
        assertTrue("readings WorkManager ran: $readings", readings > 3)
    }
}
