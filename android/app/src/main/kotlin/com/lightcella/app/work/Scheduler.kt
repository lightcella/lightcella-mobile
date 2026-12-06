package com.lightcella.app.work

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.BatteryManager
import android.os.Build
import android.provider.MediaStore
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.lightcella.app.LightcellaApp
import com.lightcella.app.WaitingFor
import com.lightcella.app.data.Status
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
            // A run that ended meanwhile has looked at the flag already: queue one instead.
            if (Backup.active.value) return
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
        val status = (context.applicationContext as LightcellaApp).status
        if (status.paused) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            context.getSystemService(JobScheduler::class.java).cancel(JOB_ID)
        }
        // A Back up now still waiting for its job stays one, with the new network.
        if (status.startRequested && status.startByJob) status.startByJob = scheduleUserJob(context, status)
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
        val changed = status.changedDuringRun
        status.changedDuringRun = false
        nextRunMinutes(outcome, changed)?.let { enqueueBackup(context, it, ExistingWorkPolicy.APPEND_OR_REPLACE) }
    }

    /** Minutes until the next run after one that ended with [outcome]; null for none. */
    internal fun nextRunMinutes(
        outcome: RunOutcome,
        /** Photos changed while it ran. */
        changed: Boolean,
    ): Long? =
        when {
            // Busy: another run holds the files; look again in a while.
            outcome == RunOutcome.BUSY -> 15

            changed && outcome != RunOutcome.NEEDS_USER -> 0

            outcome == RunOutcome.RETRY_LATER -> 60

            else -> null
        }

    private fun enqueueBackup(
        context: Context,
        delayMinutes: Long,
        policy: ExistingWorkPolicy,
    ) {
        val status = (context.applicationContext as LightcellaApp).status
        // Until the user has answered the first screen, a folder or network choice must not start a backup.
        if (!status.setupDone) return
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

    /** What [constraints] wait for now, as the phone stands: Android does not tell. Keep the two in step. */
    fun waitingFor(app: LightcellaApp): WaitingFor {
        val network = app.getSystemService(ConnectivityManager::class.java)
        val caps = network.getNetworkCapabilities(network.activeNetwork)
        val battery = app.getSystemService(BatteryManager::class.java)
        val level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return when {
            caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> WaitingFor.NETWORK

            !app.status.useMobileData &&
                !caps.hasCapability(
                    NetworkCapabilities.NET_CAPABILITY_NOT_METERED,
                )
            -> WaitingFor.WIFI

            app.status.onlyWhileCharging && !battery.isCharging -> WaitingFor.CHARGING

            // WorkManager's "battery not low" is Android's own low-battery state, near 15 %.
            level in 0..15 && !battery.isCharging -> WaitingFor.BATTERY

            else -> WaitingFor.NOTHING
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
