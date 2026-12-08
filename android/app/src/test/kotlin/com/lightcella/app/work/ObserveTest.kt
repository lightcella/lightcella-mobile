package com.lightcella.app.work

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.lightcella.app.LightcellaApp
import com.lightcella.core.RunQueue.Head
import com.lightcella.core.RunQueue.Kind
import com.lightcella.core.RunQueue.Observed
import com.lightcella.core.RunQueue.Recheck
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Each shape the backup queue and the battery recheck take, read as one value. */
@RunWith(RobolectricTestRunner::class)
class ObserveTest {
    private val app = ApplicationProvider.getApplicationContext<LightcellaApp>()

    /** Holds its thread until the test lets it go: a work that is running for as long as the test needs. */
    class Holding(
        context: Context,
        params: WorkerParameters,
    ) : Worker(context, params) {
        override fun doWork(): Result {
            release.await(10, TimeUnit.SECONDS)
            return Result.success()
        }

        companion object {
            var release = CountDownLatch(1)
        }
    }

    @Before
    fun setUp() {
        Holding.release = CountDownLatch(1)
        RealQueue.start(app)
    }

    @After
    fun tearDown() {
        Holding.release.countDown()
        RealQueue.stop()
    }

    private fun queue(
        name: String,
        policy: ExistingWorkPolicy,
        later: Boolean = false,
        vararg tags: String,
    ) {
        val request =
            OneTimeWorkRequestBuilder<Holding>()
                .apply { if (later) setInitialDelay(1, TimeUnit.HOURS) }
                .apply { tags.forEach(::addTag) }
                .build()
        WorkManager
            .getInstance(app)
            .enqueueUniqueWork(name, policy, request)
            .result
            .get()
    }

    private fun running(name: String) =
        RealQueue.await(app, name, "a work of $name runs") { works -> works.any { it.state == WorkInfo.State.RUNNING } }

    private fun observed(
        head: Head?,
        tail: List<Kind> = emptyList(),
        recheck: Recheck = Recheck.NONE,
    ) = Observed(head, tail, recheck)

    @Test
    fun nothingQueued() = assertEquals(Observed.EMPTY, Scheduler.observe(app))

    @Test
    fun aRunWaitingForItsTime() {
        queue("backup", ExistingWorkPolicy.REPLACE, later = true)
        assertEquals(observed(Head(Kind.PLAIN, running = false)), Scheduler.observe(app))
    }

    @Test
    fun aRunWaitingForTheChargerWithItsRecheck() {
        queue("backup", ExistingWorkPolicy.REPLACE, later = true, Scheduler.FOR_CHARGER)
        queue("battery-recheck", ExistingWorkPolicy.KEEP, later = true)
        assertEquals(
            observed(Head(Kind.FOR_CHARGER, running = false), recheck = Recheck(pending = true, running = false)),
            Scheduler.observe(app),
        )
    }

    @Test
    fun aBackUpNowInTheQueue() {
        queue("backup", ExistingWorkPolicy.REPLACE, later = true, Scheduler.MANUAL)
        assertEquals(observed(Head(Kind.MANUAL, running = false)), Scheduler.observe(app))
    }

    @Test
    fun aRunGoingWithOneQueuedBehindIt() {
        queue("backup", ExistingWorkPolicy.REPLACE)
        running("backup")
        queue("backup", ExistingWorkPolicy.APPEND_OR_REPLACE, later = false, Scheduler.FOR_CHARGER)
        assertEquals(
            observed(Head(Kind.PLAIN, running = true), tail = listOf(Kind.FOR_CHARGER)),
            Scheduler.observe(app),
        )
    }

    @Test
    fun aRecheckGoingWithTheNextBehindIt() {
        queue("battery-recheck", ExistingWorkPolicy.KEEP)
        running("battery-recheck")
        queue("battery-recheck", ExistingWorkPolicy.APPEND_OR_REPLACE)
        assertEquals(observed(null, recheck = Recheck(pending = true, running = true)), Scheduler.observe(app))
    }

    /** What is done is history, not the queue: the run behind it is the head. */
    @Test
    fun aRunDoneLeavesTheOneBehindItAsTheHead() {
        queue("backup", ExistingWorkPolicy.REPLACE)
        running("backup")
        queue("backup", ExistingWorkPolicy.APPEND_OR_REPLACE, later = true, Scheduler.FOR_CHARGER)
        Holding.release.countDown()
        RealQueue.await(app, "backup", "the first run is done") { works ->
            works.any { it.state == WorkInfo.State.SUCCEEDED } && works.any { it.state == WorkInfo.State.ENQUEUED }
        }
        assertEquals(observed(Head(Kind.FOR_CHARGER, running = false)), Scheduler.observe(app))
    }
}
