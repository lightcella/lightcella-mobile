package com.lightcella.app.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.Network
import android.os.BatteryManager
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.lightcella.app.LightcellaApp
import com.lightcella.app.data.Problem
import com.lightcella.app.data.StopReason
import com.lightcella.core.Battery
import com.lightcella.core.RunOutcome

/** Woken by MediaStore: starts a backup, then waits for the next change. */
class TriggerWorker(
    context: Context,
    params: WorkerParameters,
) : Worker(context, params) {
    override fun doWork(): Result {
        // Scanned here, not by a run: a run connects to the server first, and a photo that must still wait is no reason.
        try {
            Backup.scanIfIdle(applicationContext, schedule = false)
        } finally {
            // Whatever the scan did: the run scans again, and the next change must still wake the app.
            Scheduler.backupSoon(applicationContext)
            Scheduler.armTrigger(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
        }
        return Result.success()
    }
}

class BackupWorker(
    context: Context,
    params: WorkerParameters,
) : Worker(context, params) {
    private val signal = StopSignal(manual = params.inputData.getBoolean(MANUAL, false))

    /** The run was stopped for the battery falling under the minimum the user set. */
    @Volatile
    private var batteryStopped = false

    override fun doWork(): Result {
        val app = applicationContext as LightcellaApp
        // The level cannot be a constraint: a run that starts below it waits for the charger instead. Not so for a run
        // the user asked for.
        if (!signal.manual && Scheduler.belowMinimum(app)) {
            Scheduler.waitForCharger(app)
            return Result.success()
        }
        val network = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) network else null
        val watcher = watchBattery(app)
        val outcome =
            try {
                run(applicationContext, network, signal)
            } catch (e: Exception) {
                // A bug must not leave nothing queued. The hourly retry is queued behind this run, and WorkManager
                // fails what is queued behind a run that fails: the run ends as a success, and the error is logged.
                Log.e(TAG, "backup run failed", e)
                Scheduler.next(applicationContext, RunOutcome.RETRY_LATER)
                return Result.success()
            } finally {
                watcher?.let(app::unregisterReceiver)
            }
        if (batteryStopped) {
            app.status.lastStopReason = StopReason.BATTERY
            Scheduler.waitForCharger(app)
            return Result.success()
        }
        // A run the system stopped is retried by WorkManager once its constraints hold again.
        if (outcome == RunOutcome.STOPPED && signal.stopped) return Result.retry()
        Scheduler.next(applicationContext, outcome)
        return Result.success()
    }

    /** Stops the run when the battery falls under the user's minimum unless it charges; null when none is to watch. */
    private fun watchBattery(app: LightcellaApp): BroadcastReceiver? {
        if (signal.manual || app.status.minBattery == 0) return null
        val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(
                    context: Context,
                    intent: Intent,
                ) {
                    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                    if (scale <= 0 || level < 0) return
                    if (Battery.holdsBack(level * 100 / scale, plugged, app.status.minBattery)) {
                        batteryStopped = true
                        signal.stop()
                    }
                }
            }
        app.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return receiver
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
            (applicationContext as LightcellaApp).status.lastStopReason = StopReason.of(stopReason)
        }
        signal.stop()
    }

    companion object {
        const val MANUAL = "manual"
        private const val TAG = "BackupWorker"

        /** The backup itself: [Backup.run], or in a test of the queue around it, a run that ends as the test says. */
        @VisibleForTesting
        internal var run: (Context, Network?, StopSignal) -> RunOutcome = Backup::run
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
        }
        Scheduler.armTrigger(app, ExistingWorkPolicy.KEEP)
        // A run lost when the app was stopped by force would otherwise wait for the next photo.
        if (app.status.setupDone && app.status.problem?.fixedOnPhone != true) {
            Scheduler.schedule(app, ExistingWorkPolicy.KEEP)
        }
        return Result.success()
    }
}
