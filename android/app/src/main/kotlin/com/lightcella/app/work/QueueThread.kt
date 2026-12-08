package com.lightcella.app.work

import android.os.Build
import android.os.Looper
import android.util.Log
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * The one thread the backup queue is changed from. A change reads the queue, decides and acts on it (each WorkManager
 * operation waited for) before the next change starts, so no two read the same queue and act on it twice: a photo
 * coming as a run ends, a recheck as the user pauses.
 *
 * Nothing on it takes the run's lock ([Backup.exclusive], a scan), and a run does not go on it: a change made while
 * a scan or a run holds the lock would wait for that run, and every change behind it.
 */
internal object QueueThread {
    @Volatile
    private var thread: Thread? = null

    private val executor =
        Executors.newSingleThreadExecutor { task ->
            Thread(task, "backup-queue").also {
                it.isDaemon = true
                thread = it
            }
        }

    private const val TAG = "QueueThread"

    /**
     * Runs [change] after those posted before it, and returns at once: for the main thread, which must not wait. What
     * it throws is logged, as nobody reads the answer.
     */
    fun post(change: () -> Unit): Future<Unit> =
        executor.submit(
            Callable<Unit> {
                try {
                    change()
                } catch (e: RuntimeException) {
                    Log.e(TAG, "a posted change of the queue failed", e)
                }
            },
        )

    /**
     * Runs [change] after those posted before it, and waits for it to end. On the thread already (a change that calls
     * another), it runs where it is: waiting there would wait for itself. Never on the main thread, which [post]s.
     */
    fun <T> run(change: () -> T): T {
        if (Thread.currentThread() === thread) return change()
        // Robolectric runs tests on the main thread, and has no other to drive the app from.
        check(!Looper.getMainLooper().isCurrentThread || Build.FINGERPRINT == "robolectric") {
            "the main thread waited for the backup queue"
        }
        return try {
            executor.submit(Callable(change)).get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }
}
