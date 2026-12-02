package com.lightcella.app

import android.app.job.JobScheduler
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.provider.MediaStore
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters

/** Woken by MediaStore: starts a backup, then waits for the next change. */
class TriggerWorker(
    context: Context,
    params: WorkerParameters,
) : Worker(context, params) {
    override fun doWork(): Result {
        Scheduler.backupSoon(applicationContext)
        Scheduler.armTrigger(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
        return Result.success()
    }
}

class BackupWorker(
    context: Context,
    params: WorkerParameters,
) : Worker(context, params) {
    private val signal = StopSignal(manual = params.inputData.getBoolean(MANUAL, false))

    override fun doWork(): Result {
        val network = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) network else null
        val outcome = Backup.run(applicationContext, network, signal)
        // A run the system stopped is retried by WorkManager once its constraints hold again.
        if (outcome == RunOutcome.STOPPED && signal.stopped) return Result.retry()
        Scheduler.next(applicationContext, outcome)
        return Result.success()
    }

    /** Below Android 12, an expedited run (*Back up now*) is a foreground service, which needs a notification. */
    override fun getForegroundInfo(): ForegroundInfo {
        val notification = Notifications.progress(applicationContext)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(Notifications.PROGRESS_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(Notifications.PROGRESS_ID, notification)
        }
    }

    override fun onStopped() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (applicationContext as LightcellaApp).status.lastStopReason = stopReasonName(stopReason)
        }
        signal.stop()
    }

    companion object {
        const val MANUAL = "manual"
    }
}

/** Weekly: re-arms the MediaStore trigger, and records that the system still lets the app run. */
class KeepAliveWorker(
    context: Context,
    params: WorkerParameters,
) : Worker(context, params) {
    override fun doWork(): Result {
        val app = applicationContext as LightcellaApp
        app.status.aliveAt = System.currentTimeMillis()
        if (app.status.problem == Problem.STOPPED_BY_SYSTEM) {
            app.status.setProblem(null, System.currentTimeMillis())
            Notifications.update(app, null, 0, 0)
        }
        Scheduler.armTrigger(app, ExistingWorkPolicy.KEEP)
        return Result.success()
    }
}

/**
 * Why Android stopped a run, for the home screen; empty when the app stopped it itself (a settings change, a pause).
 * WorkManager's stop reasons have the values of JobScheduler's, so this serves both.
 */
internal fun stopReasonName(reason: Int) =
    when (reason) {
        WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY -> "network"

        WorkInfo.STOP_REASON_CONSTRAINT_BATTERY_NOT_LOW -> "battery"

        WorkInfo.STOP_REASON_CONSTRAINT_CHARGING -> "charging"

        WorkInfo.STOP_REASON_TIMEOUT -> "time limit"

        WorkInfo.STOP_REASON_QUOTA -> "quota"

        WorkInfo.STOP_REASON_APP_STANDBY -> "standby"

        WorkInfo.STOP_REASON_BACKGROUND_RESTRICTION -> "restricted"

        WorkInfo.STOP_REASON_DEVICE_STATE -> "device"

        WorkInfo.STOP_REASON_CANCELLED_BY_APP -> ""

        // Stopped from Android's task manager: the user's own doing, not Android's.
        WorkInfo.STOP_REASON_USER -> ""

        else -> "system"
    }
