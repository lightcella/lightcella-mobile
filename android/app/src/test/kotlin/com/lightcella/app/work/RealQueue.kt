package com.lightcella.app.work

import android.content.Context
import android.os.Looper
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import org.junit.Assert.fail
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.Executors

/**
 * WorkManager with its own threads, as on a phone: a work queued from inside a worker is in the queue while that
 * worker runs, which the synchronous test executor does not show (it takes the result first).
 */
internal object RealQueue {
    fun start(context: Context) {
        // Not shut down after the test: an earlier test's WorkManager may still hand them a task. Daemons, so they
        // keep nothing alive.
        val worker = Executors.newSingleThreadExecutor(::daemon)
        val task = Executors.newSingleThreadExecutor(::daemon)
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration
                .Builder()
                .setExecutor(worker)
                .setTaskExecutor(task)
                .build(),
            WorkManagerTestInitHelper.ExecutorsMode.PRESERVE_EXECUTORS,
        )
    }

    private fun daemon(task: Runnable) = Thread(task).apply { isDaemon = true }

    /** After a test: what it posted to the queue's thread is done before the next test starts. */
    fun stop() = QueueThread.run {}

    fun works(
        context: Context,
        name: String,
    ): List<WorkInfo> = WorkManager.getInstance(context).getWorkInfosForUniqueWork(name).get()

    /** Waits for [done] to hold of the works of [name], letting the main looper run; fails with what is there. */
    fun await(
        context: Context,
        name: String,
        what: String,
        done: (List<WorkInfo>) -> Boolean,
    ) {
        val until = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            if (done(works(context, name))) return
            Thread.sleep(20)
        }
        fail(
            "$what; \"$name\" holds ${works(context, name).map {
                "${it.state} ${it.tags.filterNot { t ->
                    '.' in t
                }}"
            }}",
        )
    }
}
