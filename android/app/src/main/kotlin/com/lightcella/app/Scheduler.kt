package com.lightcella.app

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.provider.MediaStore
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

/**
 * When backups run. Nothing runs while there is nothing to send:
 * - a new or changed photo or video wakes [TriggerWorker] through MediaStore, which starts a backup;
 * - while files are waiting, a backup follows an hour after the last one;
 * - [KeepAliveWorker] runs weekly, re-arms the trigger and records that the app may still run.
 *
 * All backups go through one unique WorkManager queue, except *Back up now* on Android 14+ (a user-initiated job);
 * [Backup] lets one run at a time go.
 */
object Scheduler {
    private const val BACKUP = "backup"
    private const val TRIGGER = "media-trigger"
    private const val KEEP_ALIVE = "keep-alive"
    internal const val JOB_ID = 1

    /** Arms everything after connecting and at each start of the app. */
    fun arm(context: Context) {
        armTrigger(context, ExistingWorkPolicy.KEEP)
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            KEEP_ALIVE,
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<KeepAliveWorker>(7, TimeUnit.DAYS).build(),
        )
    }

    fun disarm(context: Context) {
        val work = WorkManager.getInstance(context)
        listOf(BACKUP, TRIGGER, KEEP_ALIVE).forEach(work::cancelUniqueWork)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            context.getSystemService(JobScheduler::class.java).cancel(JOB_ID)
        }
    }

    internal fun armTrigger(
        context: Context,
        policy: ExistingWorkPolicy,
    ) {
        val constraints =
            Constraints
                .Builder()
                .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
                .addContentUriTrigger(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
                // Waits for the camera to finish writing, and for a burst to end, before waking the app.
                .setTriggerContentUpdateDelay(30, TimeUnit.SECONDS)
                .setTriggerContentMaxDelay(5, TimeUnit.MINUTES)
                .build()
        WorkManager
            .getInstance(context)
            .enqueueUniqueWork(
                TRIGGER,
                policy,
                OneTimeWorkRequestBuilder<TriggerWorker>().setConstraints(constraints).build(),
            )
    }

    /**
     * A backup as soon as the constraints allow. A run in progress scanned before the change: it is told to run once
     * more when it ends, instead of a second request piling up behind it. One only waiting for its hour is replaced.
     */
    fun backupSoon(context: Context) {
        if ((context.applicationContext as LightcellaApp).status.paused) return
        if (Backup.active.value) {
            (context.applicationContext as LightcellaApp).status.changedDuringRun = true
            return
        }
        enqueueBackup(context, delayMinutes = 0, ExistingWorkPolicy.REPLACE)
    }

    /** Stops the run in progress and anything waiting; MediaStore triggers still come, and find backups paused. */
    fun pause(context: Context) {
        val status = (context.applicationContext as LightcellaApp).status
        status.paused = true
        status.startRequested = false
        WorkManager.getInstance(context).cancelUniqueWork(BACKUP)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            context.getSystemService(JobScheduler::class.java).cancel(JOB_ID)
        }
        BackupTile.refresh(context)
    }

    fun resume(context: Context) {
        (context.applicationContext as LightcellaApp).status.paused = false
        // Queued now, rather than noted for a run that is still stopping: a stopped run starts no other. Replacing
        // also drops a run left waiting for its hour.
        enqueueBackup(context, delayMinutes = 0, ExistingWorkPolicy.REPLACE)
        BackupTile.refresh(context)
    }

    /**
     * After a settings change: the waiting run takes the new constraints, and a run in progress stops (it goes on from
     * the server's offset), so turning mobile data off takes effect at once.
     */
    fun restart(context: Context) {
        if ((context.applicationContext as LightcellaApp).status.paused) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            context.getSystemService(JobScheduler::class.java).cancel(JOB_ID)
        }
        enqueueBackup(context, delayMinutes = 0, ExistingWorkPolicy.REPLACE)
    }

    /** After the user-initiated job was stopped: the queue goes on as soon as its constraints allow, unless the user stopped it. */
    internal fun afterJobStopped(
        context: Context,
        byUser: Boolean,
    ) {
        if ((context.applicationContext as LightcellaApp).status.paused) return
        if (byUser) {
            enqueueBackup(context, delayMinutes = 60, ExistingWorkPolicy.APPEND_OR_REPLACE)
        } else {
            // In place of a run waiting for its hour, which would otherwise hold this one back.
            enqueueBackup(context, delayMinutes = 0, ExistingWorkPolicy.REPLACE)
        }
    }

    /** A run as soon as the constraints allow, unless one is already queued or going: that one will do. */
    fun ensureScheduled(context: Context) {
        if ((context.applicationContext as LightcellaApp).status.paused) return
        enqueueBackup(context, delayMinutes = 0, ExistingWorkPolicy.KEEP)
    }

    /** The next run after this one: at once when photos changed meanwhile, else in an hour for the files waiting. */
    internal fun next(
        context: Context,
        outcome: RunOutcome,
    ) {
        val status = (context.applicationContext as LightcellaApp).status
        val again = status.changedDuringRun
        status.changedDuringRun = false
        when {
            // Busy: another run holds the files; look again in a while.
            outcome == RunOutcome.BUSY -> {
                enqueueBackup(context, 15, ExistingWorkPolicy.APPEND_OR_REPLACE)
            }

            again && outcome != RunOutcome.BLOCKED -> {
                enqueueBackup(context, 0, ExistingWorkPolicy.APPEND_OR_REPLACE)
            }

            outcome == RunOutcome.PENDING -> {
                enqueueBackup(context, 60, ExistingWorkPolicy.APPEND_OR_REPLACE)
            }

            else -> {}
        }
    }

    private fun enqueueBackup(
        context: Context,
        delayMinutes: Long,
        policy: ExistingWorkPolicy,
    ) {
        val status = (context.applicationContext as LightcellaApp).status
        // A Back up now still waiting in the queue stays one, whatever replaces it: at once, whatever the battery.
        val manual = status.startRequested && !status.startByJob
        val request =
            OneTimeWorkRequestBuilder<BackupWorker>()
                .setConstraints(constraints(status, manual))
                .apply {
                    if (manual) {
                        setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                        setInputData(workDataOf(BackupWorker.MANUAL to true))
                    } else {
                        setInitialDelay(delayMinutes, TimeUnit.MINUTES)
                    }
                }
                // A run Android stops after its time limit goes on soon after, not after a growing wait.
                .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
                .build()
        WorkManager.getInstance(context).enqueueUniqueWork(BACKUP, policy, request)
    }

    /**
     * *Back up now*: on Android 14+ a user-initiated data transfer job, which the system lets run as long as it needs
     * and shows in a notification. Below, or when the system refuses the job, an expedited run of the queue. Does
     * nothing while a run is in progress.
     */
    fun backupNow(context: Context) {
        val status = (context.applicationContext as LightcellaApp).status
        if (Backup.active.value || status.paused) return
        status.startRequested = true
        status.startByJob = scheduleUserJob(context, status)
        if (!status.startByJob) enqueueBackup(context, delayMinutes = 0, ExistingWorkPolicy.REPLACE)
    }

    /** False below Android 14, or when the system refused the job, as it does for an app no longer in front. */
    private fun scheduleUserJob(
        context: Context,
        status: Status,
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return false
        val network =
            NetworkRequest
                .Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                // A home server is often reached through WireGuard or Tailscale.
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .apply { if (!status.useMobileData) addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) }
                .build()
        val job =
            JobInfo
                .Builder(JOB_ID, ComponentName(context, BackupJobService::class.java))
                .setUserInitiated(true)
                .setRequiredNetwork(network)
                .setEstimatedNetworkBytes(
                    JobInfo.NETWORK_BYTES_UNKNOWN.toLong(),
                    JobInfo.NETWORK_BYTES_UNKNOWN.toLong(),
                ).build()
        return try {
            context.getSystemService(JobScheduler::class.java).schedule(job) == JobScheduler.RESULT_SUCCESS
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun constraints(
        status: Status,
        manual: Boolean,
    ) = Constraints
        .Builder()
        .setRequiredNetworkType(if (status.useMobileData) NetworkType.CONNECTED else NetworkType.UNMETERED)
        // A low battery waits, except for a run the user asked for.
        .setRequiresBatteryNotLow(!manual)
        .setRequiresCharging(status.onlyWhileCharging && !manual)
        .build()
}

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
