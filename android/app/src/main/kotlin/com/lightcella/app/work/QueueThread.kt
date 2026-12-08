package com.lightcella.app.work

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

    /** Runs [change] after those posted before it, and returns at once: for the main thread, which must not wait. */
    fun <T> post(change: () -> T): Future<T> = executor.submit(Callable(change))

    /**
     * Runs [change] after those posted before it, and waits for it to end. On the thread already (a change that calls
     * another), it runs where it is: waiting there would wait for itself.
     */
    fun <T> run(change: () -> T): T {
        if (Thread.currentThread() === thread) return change()
        return try {
            post(change).get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }
}
