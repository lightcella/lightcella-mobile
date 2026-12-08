package com.lightcella.app.work

import androidx.test.core.app.ApplicationProvider
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.lightcella.app.LightcellaApp
import com.lightcella.core.FolderRule
import com.lightcella.core.RunOutcome
import com.lightcella.core.RunQueue
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Changes to the queue, one after the other on one thread. */
@RunWith(RobolectricTestRunner::class)
class QueueThreadTest {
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

    @Test
    fun changesRunInTheOrderTheyCameAndOneAtATime() {
        val seen = Collections.synchronizedList(mutableListOf<String>())
        val first = CountDownLatch(1)
        QueueThread.post {
            first.await(10, TimeUnit.SECONDS)
            seen += "first"
        }
        QueueThread.post { seen += "second" }
        val pool = Executors.newSingleThreadExecutor()
        // A caller that waits waits for those before it, however long they take.
        val third = pool.submit { QueueThread.run { seen += "third" } }
        // However long the first takes: nothing behind it has run, and the caller that waits is still waiting.
        assertFalse(third.isDone)
        assertEquals(emptyList<String>(), seen.toList())
        first.countDown()
        third.get(10, TimeUnit.SECONDS)
        assertEquals(listOf("first", "second", "third"), seen.toList())
        pool.shutdown()
    }

    /** A change that makes another runs it where it is: waiting for the thread from the thread would wait for ever. */
    @Test
    fun aChangeInsideAChangeRunsAtOnce() {
        val inner = QueueThread.run { QueueThread.run { Thread.currentThread().name } }
        assertEquals("backup-queue", inner)
    }

    /** Nobody reads what a posted change returns: one that fails must not stop the next. */
    @Test
    fun aPostedChangeThatFailsLeavesTheThreadGoing() {
        QueueThread.post { throw IllegalStateException("a bug") }.get(5, TimeUnit.SECONDS)
        assertEquals(1, QueueThread.run { 1 })
    }

    @Test
    fun whatAChangeThrowsComesBackToItsCaller() {
        val thrown = runCatching { QueueThread.run { throw IllegalStateException("a bug") } }.exceptionOrNull()
        assertTrue(thrown is IllegalStateException)
        // And the thread goes on with the next.
        assertEquals(1, QueueThread.run { 1 })
    }

    /** A run in progress holds no change back: a photo, a pause, a recheck go while it sends. */
    @Test
    fun aRunGoingDoesNotHoldTheQueueThread() {
        val going = CountDownLatch(1)
        val release = CountDownLatch(1)
        BackupWorker.run = { _, _, _ ->
            going.countDown()
            release.await(10, TimeUnit.SECONDS)
            RunOutcome.DONE
        }
        WorkManager
            .getInstance(app)
            .enqueueUniqueWork("backup", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<BackupWorker>().build())
            .result
            .get()
        // WorkManager starts it from the main thread, which a Robolectric test has to let run.
        RealQueue.await(app, "backup", "the run starts") { going.count == 0L }
        val change =
            Executors.newSingleThreadExecutor().submit<RunQueue.Observed> {
                QueueThread.run { Scheduler.observe(app) }
            }
        val queue = change.get(5, TimeUnit.SECONDS)
        assertTrue("$queue", queue.head!!.running)
        release.countDown()
        RealQueue.await(app, "backup", "the run is done") { works ->
            works.none { it.state == WorkInfo.State.RUNNING }
        }
    }
}
