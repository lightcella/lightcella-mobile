package com.lightcella.app

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.provider.MediaStore
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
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
 * All backups go through one unique WorkManager queue.
 */
object Scheduler {
    private const val BACKUP = "backup"
    private const val TRIGGER = "media-trigger"
    private const val KEEP_ALIVE = "keep-alive"
    private const val JOB_ID = 1

    /** Arms everything after connecting, after a settings change and at each start of the app. */
    fun arm(context: Context) {
        val work = WorkManager.getInstance(context)
        armTrigger(context, ExistingWorkPolicy.KEEP)
        work.enqueueUniquePeriodicWork(
            KEEP_ALIVE,
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<KeepAliveWorker>(7, TimeUnit.DAYS).build(),
        )
    }

    fun disarm(context: Context) {
        val work = WorkManager.getInstance(context)
        listOf(BACKUP, TRIGGER, KEEP_ALIVE).forEach(work::cancelUniqueWork)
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
     * A backup as soon as the constraints allow. A run already going is left alone; one only waiting for its hour is
     * replaced, so new photos do not wait that hour.
     */
    fun backupSoon(context: Context) {
        val running =
            WorkManager
                .getInstance(context)
                .getWorkInfosForUniqueWork(BACKUP)
                .get()
                .any { it.state == WorkInfo.State.RUNNING }
        enqueueBackup(context, delayMinutes = 0, if (running) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE)
    }

    /** The next backup, an hour after this one, for the files still waiting. */
    fun backupLater(context: Context) = enqueueBackup(context, delayMinutes = 60, ExistingWorkPolicy.APPEND_OR_REPLACE)

    private fun enqueueBackup(
        context: Context,
        delayMinutes: Long,
        policy: ExistingWorkPolicy,
    ) {
        val status = (context.applicationContext as LightcellaApp).status
        val request =
            OneTimeWorkRequestBuilder<BackupWorker>()
                .setConstraints(constraints(status, manual = false))
                .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
                .build()
        WorkManager.getInstance(context).enqueueUniqueWork(BACKUP, policy, request)
    }

    /**
     * *Back up now*: on Android 14+ a user-initiated data transfer job, which the system lets run as long as it needs
     * and shows in a notification. Below, an expedited run of the queue.
     */
    fun backupNow(context: Context) {
        val status = (context.applicationContext as LightcellaApp).status
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val network =
                NetworkRequest
                    .Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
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
            context.getSystemService(JobScheduler::class.java).schedule(job)
        } else {
            val request =
                OneTimeWorkRequestBuilder<BackupWorker>()
                    .setConstraints(constraints(status, manual = true))
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .setInputData(workDataOf(BackupWorker.MANUAL to true))
                    .build()
            WorkManager.getInstance(context).enqueueUniqueWork(BACKUP, ExistingWorkPolicy.REPLACE, request)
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
        val outcome =
            Backup.run(
                applicationContext,
                if (Build.VERSION.SDK_INT >=
                    Build.VERSION_CODES.P
                ) {
                    network
                } else {
                    null
                },
                signal,
            )
        if (outcome == RunOutcome.PENDING) Scheduler.backupLater(applicationContext)
        // A stopped run is retried by WorkManager once its constraints hold again.
        return if (outcome == RunOutcome.STOPPED && signal.stopped) Result.retry() else Result.success()
    }

    override fun onStopped() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (applicationContext as LightcellaApp).status.lastStopReason = stopReasonName(stopReason)
        }
        signal.stop()
    }

    private fun stopReasonName(reason: Int) =
        when (reason) {
            WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY -> "network"
            WorkInfo.STOP_REASON_CONSTRAINT_BATTERY_NOT_LOW -> "battery"
            WorkInfo.STOP_REASON_CONSTRAINT_CHARGING -> "charging"
            WorkInfo.STOP_REASON_TIMEOUT -> "timeout"
            WorkInfo.STOP_REASON_QUOTA -> "quota"
            WorkInfo.STOP_REASON_APP_STANDBY -> "standby"
            WorkInfo.STOP_REASON_BACKGROUND_RESTRICTION -> "restricted"
            WorkInfo.STOP_REASON_DEVICE_STATE -> "device"
            else -> "system"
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
        (applicationContext as LightcellaApp).status.aliveAt = System.currentTimeMillis()
        Scheduler.armTrigger(applicationContext, ExistingWorkPolicy.KEEP)
        return Result.success()
    }
}
