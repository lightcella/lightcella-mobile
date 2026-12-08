package com.lightcella.app.work

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Build
import androidx.annotation.RequiresApi
import com.lightcella.app.LightcellaApp
import com.lightcella.app.data.StopReason
import com.lightcella.core.RunOutcome
import kotlin.concurrent.thread

/** *Back up now* on Android 14+: a user-initiated data transfer job, which shows its own notification while it runs. */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class BackupJobService : JobService() {
    @Volatile
    private var signal: StopSignal? = null

    override fun onStartJob(params: JobParameters): Boolean {
        setNotification(
            params,
            Notifications.PROGRESS_ID,
            Notifications.progress(this),
            JOB_END_NOTIFICATION_POLICY_REMOVE,
        )
        val stop = StopSignal(manual = true).also { signal = it }
        thread(name = "backup-now") {
            val outcome = Backup.run(applicationContext, params.network, stop)
            if (!stop.stopped) {
                Scheduler.next(applicationContext, outcome)
                // A run queued for photos this one sent would only connect for nothing.
                if (outcome == RunOutcome.DONE) Scheduler.dropIfNothingToDo(applicationContext)
            }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        (application as LightcellaApp).status.lastStopReason = StopReason.of(params.stopReason)
        signal?.stop()
        // Stopped by the app itself (pause, a settings change, disconnect): that has seen to the queue already.
        if (params.stopReason == JobParameters.STOP_REASON_CANCELLED_BY_APP) return false
        // What is left goes with the queue, from where the server says it stopped. Posted: this is the main thread.
        val byUser = params.stopReason == JobParameters.STOP_REASON_USER
        QueueThread.post { Scheduler.afterJobStopped(applicationContext, byUser) }
        return false
    }
}
