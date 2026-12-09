package com.lightcella.app.data

import android.os.OperationCanceledException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A blocking read stops when its caller does, while it runs: real threads, as a SQLite query is on one. */
@RunWith(RobolectricTestRunner::class)
class RunCancellableTest {
    @Test
    fun theBlockGivesItsResult() =
        runBlocking {
            assertEquals(7, runCancellable(Dispatchers.IO) { 7 })
        }

    @Test
    fun cancellingTheCallerCancelsTheSignalWhileTheBlockIsStillRunning() =
        runBlocking {
            val started = CountDownLatch(1)
            val signalled = CountDownLatch(1)
            val job =
                launch(Dispatchers.Default) {
                    runCancellable(Dispatchers.IO) { signal ->
                        signal.setOnCancelListener { signalled.countDown() }
                        started.countDown()
                        // Blocks as a long query does, until its signal is cancelled; a failure ends after ten
                        // seconds, with the block still not told, instead of hanging.
                        check(signalled.await(10, TimeUnit.SECONDS)) { "The signal was not cancelled while running" }
                        throw OperationCanceledException()
                    }
                }
            assertTrue(started.await(10, TimeUnit.SECONDS))
            job.cancel()
            job.join()
            assertEquals(0L, signalled.count)
        }
}
