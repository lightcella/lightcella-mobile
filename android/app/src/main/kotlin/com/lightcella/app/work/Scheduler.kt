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
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Operation
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.lightcella.app.LightcellaApp
import com.lightcella.app.WaitingFor
import com.lightcella.app.data.Status
import com.lightcella.app.data.StopReason
import com.lightcella.core.Battery
import com.lightcella.core.Plan
import com.lightcella.core.RunOutcome
import com.lightcella.core.RunQueue
import com.lightcella.core.Scheduling
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

/**
 * When backups run. Nothing runs while there is nothing to send:
 * - a new or changed photo or video wakes [TriggerWorker] through MediaStore, which starts a backup;
 * - a photo waits the wait before backing up before it is sent: a run is queued for when the first of those waiting has waited enough;
 * - while files that may be sent are waiting, a backup follows an hour after the last one;
 * - [KeepAliveWorker] runs weekly, re-arms the trigger and records that the app may still run;
 * - while a run waits for the charger, [BatteryRecheckWorker] reads the level again every [Battery.RECHECK].
 *
 * All backups go through one unique WorkManager queue, except *Back up now* on Android 14+ (a user-initiated job);
 * [Backup] lets one run at a time go.
 */
object Scheduler {
    private const val BACKUP = "backup"
    private const val TRIGGER = "media-trigger"
    private const val KEEP_ALIVE = "keep-alive"
    private const val BATTERY_RECHECK = "battery-recheck"
    private const val TAG = "Scheduler"

    /** The tag of a run queued for the charger because the battery was under the user's minimum. */
    internal const val FOR_CHARGER = "for-charger"

    /** The tag of a *Back up now* queued as a run: WorkManager tells tags, not input data. */
    internal const val MANUAL = "manual"

    internal const val JOB_ID = 1

    /** Arms everything after connecting and at each start of the app. */
    fun arm(context: Context): Unit =
        QueueThread.run {
            armTrigger(context, ExistingWorkPolicy.KEEP)
            WorkManager
                .getInstance(context)
                .enqueueUniquePeriodicWork(
                    KEEP_ALIVE,
                    ExistingPeriodicWorkPolicy.KEEP,
                    PeriodicWorkRequestBuilder<KeepAliveWorker>(7, TimeUnit.DAYS).build(),
                ).await()
        }

    fun disarm(context: Context): Unit =
        QueueThread.run {
            val work = WorkManager.getInstance(context)
            listOf(BACKUP, TRIGGER, KEEP_ALIVE, BATTERY_RECHECK).forEach { work.cancelUniqueWork(it).await() }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                context.getSystemService(JobScheduler::class.java).cancel(JOB_ID)
            }
        }

    internal fun armTrigger(
        context: Context,
        policy: ExistingWorkPolicy,
    ): Unit =
        QueueThread.run {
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
                ).await()
        }

    /**
     * A backup when something is to be sent: as soon as the constraints allow for what has waited enough, else when
     * the first has. A run in progress scanned before the change: it is told to run once more when it ends, instead of
     * a second request piling up behind it. One only waiting for its hour is replaced.
     *
     * With [unscanned], the store may lack what the phone has (photos came while a problem kept the app from looking):
     * a run at once, which scans, rather than one for what is known.
     */
    fun backupSoon(
        context: Context,
        unscanned: Boolean = false,
    ): Unit =
        QueueThread.run {
            if ((context.applicationContext as LightcellaApp).status.paused) return@run
            if (Backup.active.value) {
                (context.applicationContext as LightcellaApp).status.changedDuringRun = true
                // A run that ended meanwhile has looked at the flag already: queue one instead.
                if (Backup.active.value) return@run
            }
            if (unscanned) {
                enqueueBackup(
                    context,
                    delay = Duration.ZERO,
                    ExistingWorkPolicy.REPLACE,
                )
            } else {
                schedule(context, ExistingWorkPolicy.REPLACE)
            }
        }

    /**
     * Queues the next run for what the store has waiting: now if any of it has waited enough, else when the first has;
     * none when nothing waits. With [ExistingWorkPolicy.KEEP] a run already queued stays, whatever its time.
     */
    internal fun schedule(
        context: Context,
        policy: ExistingWorkPolicy,
    ): Unit =
        QueueThread.run {
            val app = context.applicationContext as LightcellaApp
            if (app.status.paused) return@run
            // Replacing would stop the run going; it is told to look again when it ends instead.
            if (policy == ExistingWorkPolicy.REPLACE && Backup.active.value) {
                app.status.changedDuringRun = true
                return@run
            }
            val plan =
                scheduling(app).now(
                    System.currentTimeMillis() / 1000,
                    app.status.retryDueAt,
                    keep = policy == ExistingWorkPolicy.KEEP,
                    reason = keepsARun(app),
                )
            apply(context, plan, policy)
        }

    /** Stores what [plan] says is owed, then queues its run or drops the one queued. */
    private fun apply(
        context: Context,
        plan: Plan,
        policy: ExistingWorkPolicy,
    ) {
        plan.retryDueAt?.let { (context.applicationContext as LightcellaApp).status.retryDueAt = it }
        plan.runIn?.let { enqueueBackup(context, it, policy) }
        if (plan.cancel) {
            WorkManager
                .getInstance(context)
                .cancelUniqueWork(BACKUP)
                .await()
        }
    }

    /** When the photos that must still wait are sent (seconds since the epoch); null when something is ready or none. */
    fun sendingAt(app: LightcellaApp): Long? {
        val waiting = app.status.waiting
        val readyAt = waiting.readyAt(System.currentTimeMillis() / 1000)
        val pending = app.store.pending(readyAt)
        return pending.firstToRipen?.takeIf { pending.ready == 0 }?.let(waiting::readyOf)
    }

    /** Cancels the queued run when it has nothing to send. Not from a [BackupWorker], which it would cancel. */
    internal fun dropIfNothingToDo(context: Context): Unit =
        QueueThread.run {
            val app = context.applicationContext as LightcellaApp
            if (scheduling(app).nothingToDo(keepsARun(app))) {
                WorkManager
                    .getInstance(context)
                    .cancelUniqueWork(BACKUP)
                    .await()
            }
        }

    private fun scheduling(app: LightcellaApp) =
        Scheduling(app.store, app.status.waiting, app.status.lastRunReadyAt, app.status.lastRunAt)

    /**
     * Whether a queued run is still owed with nothing waiting (a problem, a failing Keystore, a server that could not be
     * reached): what it was queued for may be gone, say a photo deleted while it waited, but the run is what finds out.
     */
    private fun keepsARun(app: LightcellaApp): Boolean {
        val status = app.status
        return Backup.active.value || status.startRequested || status.problem != null ||
            status.keystoreFailures > 0 || status.lastStopReason == StopReason.UNREACHABLE
    }

    /** Stops the run in progress and anything waiting; MediaStore triggers still come, and find backups paused. */
    fun pause(context: Context): Unit =
        QueueThread.run {
            val status = (context.applicationContext as LightcellaApp).status
            status.paused = true
            status.startRequested = false
            WorkManager
                .getInstance(context)
                .cancelUniqueWork(BACKUP)
                .await()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                context.getSystemService(JobScheduler::class.java).cancel(JOB_ID)
            }
            BackupTile.refresh(context)
        }

    fun resume(context: Context): Unit =
        QueueThread.run {
            (context.applicationContext as LightcellaApp).status.paused = false
            // Queued now, rather than noted for a run that is still stopping: a stopped run starts no other. Replacing
            // also drops a run left waiting for its hour.
            enqueueBackup(context, delay = Duration.ZERO, ExistingWorkPolicy.REPLACE)
            BackupTile.refresh(context)
        }

    /**
     * After a settings change: the waiting run takes the new constraints, and a run in progress stops (it goes on from
     * the server's offset), so turning mobile data off takes effect at once.
     */
    fun restart(context: Context): Unit =
        QueueThread.run {
            val status = (context.applicationContext as LightcellaApp).status
            if (status.paused) return@run
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                context.getSystemService(JobScheduler::class.java).cancel(JOB_ID)
            }
            // A Back up now still waiting for its job stays one, with the new network.
            if (status.startRequested && status.startByJob) status.startByJob = scheduleUserJob(context, status)
            enqueueBackup(context, delay = Duration.ZERO, ExistingWorkPolicy.REPLACE)
        }

    /** After the user-initiated job was stopped: the queue goes on as soon as its constraints allow, unless the user stopped it. */
    internal fun afterJobStopped(
        context: Context,
        byUser: Boolean,
    ): Unit =
        QueueThread.run {
            val status = (context.applicationContext as LightcellaApp).status
            if (status.paused) return@run
            if (byUser) {
                status.retryDueAt = System.currentTimeMillis() / 1000 + Scheduling.RETRY.inWholeSeconds
                enqueueBackup(context, delay = Scheduling.RETRY, ExistingWorkPolicy.APPEND_OR_REPLACE)
            } else {
                // In place of a run waiting for its hour, which would otherwise hold this one back.
                enqueueBackup(context, delay = Duration.ZERO, ExistingWorkPolicy.REPLACE)
            }
        }

    /**
     * The next run after this one: the retry this outcome owes is stored, and the run is queued for the sooner of it and
     * the time the first photo still waiting is ready. Photos that changed meanwhile were not scanned (a run holds the
     * scan): they are now. Called from *Back up now*'s job when its run ends.
     */
    internal fun next(
        context: Context,
        outcome: RunOutcome,
    ) {
        val app = context.applicationContext as LightcellaApp
        val status = app.status
        val changed =
            QueueThread.run {
                val changed = status.changedDuringRun
                status.changedDuringRun = false
                // Owed before anything else reads it: the scan below may take a while.
                status.retryDueAt = Scheduling.retryDueAt(outcome, System.currentTimeMillis() / 1000, status.paused)
                changed
            }
        // Photos that waited enough while it ran, or changed meanwhile, are due; the rest of the files left are for the
        // retry, and only a photo still waiting can come sooner. Not on the queue's thread: the scan holds the lock.
        if (changed && !status.paused && (outcome == RunOutcome.DONE || outcome == RunOutcome.RETRY_LATER)) {
            runCatching { Backup.scanIfIdle(app, schedule = false) }
        }
        QueueThread.run {
            val plan = scheduling(app).afterRun(outcome, System.currentTimeMillis() / 1000, status.paused)
            apply(context, plan.copy(retryDueAt = null), ExistingWorkPolicy.APPEND_OR_REPLACE)
        }
    }

    private fun enqueueBackup(
        context: Context,
        delay: Duration,
        policy: ExistingWorkPolicy,
        mustCharge: Boolean = belowMinimum(context),
    ) {
        val status = (context.applicationContext as LightcellaApp).status
        // Until the user has answered the first screen, a folder or network choice must not start a backup.
        if (!status.setupDone) return
        // A Back up now still waiting in the queue stays one, whatever replaces it: at once, whatever the battery.
        val manual = status.startRequested && !status.startByJob
        val request = backupRequest(status, delay, manual, mustCharge).build()
        WorkManager
            .getInstance(context)
            .enqueueUniqueWork(BACKUP, policy, request)
            .await()
        if (mustCharge && !manual) recheckBattery(context)
    }

    private fun backupRequest(
        status: Status,
        delay: Duration,
        manual: Boolean,
        mustCharge: Boolean,
    ) = OneTimeWorkRequestBuilder<BackupWorker>()
        .setConstraints(constraints(status, manual, mustCharge))
        .apply {
            if (manual) {
                setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                setInputData(workDataOf(BackupWorker.MANUAL to true))
                addTag(MANUAL)
            } else {
                setInitialDelay(delay.toJavaDuration())
                if (mustCharge) addTag(FOR_CHARGER)
            }
        }
        // A run Android stops after its time limit goes on soon after, not after a growing wait.
        .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)

    /**
     * *Back up now*: on Android 14+ a user-initiated data transfer job, which the system lets run as long as it needs
     * and shows in a notification. Below, or when the system refuses the job, an expedited run of the queue. Does
     * nothing while a run is in progress.
     */
    fun backupNow(context: Context): Unit =
        QueueThread.run {
            val status = (context.applicationContext as LightcellaApp).status
            if (Backup.active.value || status.paused) return@run
            // Every explicit "do it now" comes through here: what is on the phone now goes without waiting.
            status.sentAnywayAt = System.currentTimeMillis() / 1000
            status.startRequested = true
            status.startByJob = scheduleUserJob(context, status)
            if (!status.startByJob) enqueueBackup(context, delay = Duration.ZERO, ExistingWorkPolicy.REPLACE)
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
            caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> {
                WaitingFor.NETWORK
            }

            !app.status.useMobileData &&
                !caps.hasCapability(
                    NetworkCapabilities.NET_CAPABILITY_NOT_METERED,
                )
            -> {
                WaitingFor.WIFI
            }

            app.status.onlyWhileCharging && !battery.isCharging -> {
                WaitingFor.CHARGING
            }

            // The user's own minimum, before Android's: what they can change. Not for Back up now, which ignores it.
            !app.status.startRequested && band(app) == Battery.Band.UNDER -> {
                WaitingFor.MINIMUM_BATTERY
            }

            // WorkManager's "battery not low" is Android's own low-battery state, near 15 %.
            level in 0..15 && !battery.isCharging -> {
                WaitingFor.BATTERY
            }

            else -> {
                WaitingFor.NOTHING
            }
        }
    }

    /**
     * Where the battery stands against the minimum the user set: under it and not charging, a run waits for the charger
     * instead, the one thing that raises it, as a level cannot be a constraint.
     */
    internal fun band(context: Context): Battery.Band {
        val status = (context.applicationContext as LightcellaApp).status
        return BatteryState.now(context)?.band(status.minBattery) ?: Battery.Band.OVER
    }

    private fun belowMinimum(context: Context) = band(context) == Battery.Band.UNDER

    /**
     * A worker's first act: whether its run goes, or is queued again for the charger. Nothing before it: a run
     * WorkManager starts while a change replaces it finds, here, that it is no longer the head, and does nothing.
     */
    internal fun startCheck(
        context: Context,
        id: UUID,
        origin: RunQueue.Kind,
        stopped: () -> Boolean,
    ): List<RunQueue.Effect> =
        QueueThread.run {
            val read = read(context)
            decide(context, read, RunQueue.Event.StartCheck(origin, read.isRunning(id) && !stopped()))
        }

    /**
     * A worker's last act, after its run: what follows it. [threw]: the run failed on a bug, and [outcome] is
     * [RunOutcome.RETRY_LATER] in its place. Photos that changed meanwhile were not scanned (a run holds the scan): they
     * are now, before, as the queue's thread takes no lock.
     */
    internal fun runEnded(
        context: Context,
        id: UUID,
        outcome: RunOutcome,
        batteryStopped: Boolean,
        threw: Boolean,
        stopped: () -> Boolean,
    ): List<RunQueue.Effect> {
        val app = context.applicationContext as LightcellaApp
        val status = app.status
        // Photos that waited enough while it ran, or changed meanwhile, are due; the rest of the files left are for the
        // retry, and only a photo still waiting can come sooner.
        if (status.changedDuringRun && !status.paused &&
            (outcome == RunOutcome.DONE || outcome == RunOutcome.RETRY_LATER)
        ) {
            runCatching { Backup.scanIfIdle(app, schedule = false) }
        }
        return QueueThread.run {
            val read = read(context)
            val current = read.isRunning(id) && !stopped()
            val now = System.currentTimeMillis() / 1000
            if (current && outcome != RunOutcome.STOPPED) {
                status.changedDuringRun = false
                status.retryDueAt = Scheduling.retryDueAt(outcome, now, status.paused)
            }
            val next = scheduling(app).afterRun(outcome, now, status.paused).runIn
            val want = next?.let { RunQueue.Want.RunIn(it) } ?: RunQueue.Want.Nothing(drop = false)
            decide(context, read, RunQueue.Event.RunEnded(current, outcome, batteryStopped, threw, want))
        }
    }

    /**
     * Has the level read again in [Battery.RECHECK], for [Battery.recheck]. [ExistingWorkPolicy.KEEP] leaves one already
     * queued as it is, so that runs queued often do not put it off; [BatteryRecheckWorker] queues the next behind itself.
     */
    internal fun recheckBattery(
        context: Context,
        policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP,
    ): Unit =
        QueueThread.run {
            WorkManager
                .getInstance(context)
                .enqueueUniqueWork(
                    BATTERY_RECHECK,
                    policy,
                    OneTimeWorkRequestBuilder<BatteryRecheckWorker>()
                        .setInitialDelay(Battery.RECHECK.toJavaDuration())
                        .build(),
                ).await()
        }

    /** The level read again while a run may wait for the charger: what [Battery.recheck] says, done. */
    internal fun recheck(context: Context): Unit = QueueThread.run { recheckNow(context) }

    private fun recheckNow(context: Context) {
        val app = context.applicationContext as LightcellaApp
        val backup = works(context, BACKUP)
        val queue = observed(backup, works(context, BATTERY_RECHECK))
        val head = queue.head
        val run =
            when {
                head?.kind == RunQueue.Kind.FOR_CHARGER && !head.running -> {
                    Battery.ChargerRun.QUEUED
                }

                // Behind a run going on, or the run itself, which reads the level as it goes.
                head?.kind == RunQueue.Kind.FOR_CHARGER || RunQueue.Kind.FOR_CHARGER in queue.tail -> {
                    Battery.ChargerRun.BEHIND_RUN
                }

                else -> {
                    Battery.ChargerRun.NONE
                }
            }
        when (Battery.recheck(run, belowMinimum(app), app.status.paused)) {
            Battery.Recheck.Stop -> {}

            Battery.Recheck.Again -> {
                recheckBattery(context, ExistingWorkPolicy.APPEND_OR_REPLACE)
            }

            Battery.Recheck.Release -> {
                release(app, headOf(backup)!!)
            }
        }
    }

    /** The backup queue and the battery recheck, as they stand. */
    internal fun observe(context: Context): RunQueue.Observed = read(context).observed

    /** The queue as read, with the work at its head: a worker is current while it is that head, running. */
    private class Read(
        val observed: RunQueue.Observed,
        val head: WorkInfo?,
    ) {
        fun isRunning(id: UUID) = head?.id == id && head.state == WorkInfo.State.RUNNING
    }

    private fun read(context: Context): Read {
        val backup = works(context, BACKUP)
        return Read(observed(backup, works(context, BATTERY_RECHECK)), headOf(backup))
    }

    private fun phone(app: LightcellaApp): RunQueue.Phone {
        val status = app.status
        return RunQueue.Phone(
            setUp = status.setupDone,
            paused = status.paused,
            band = band(app),
            manual =
                when {
                    !status.startRequested -> RunQueue.Manual.NONE
                    status.startByJob -> RunQueue.Manual.AS_JOB
                    else -> RunQueue.Manual.IN_QUEUE
                },
            runActive = Backup.active.value,
        )
    }

    /** What [event] does to the queue as [read]: decided in [RunQueue.step], then done, in order. */
    private fun decide(
        context: Context,
        read: Read,
        event: RunQueue.Event,
    ): List<RunQueue.Effect> {
        val app = context.applicationContext as LightcellaApp
        val effects = RunQueue.step(read.observed, phone(app), event)
        effects.forEach { act(app, read, it) }
        return effects
    }

    /** What to do with a cell the queue should not reach: logged on a phone, failed on in a test. */
    @VisibleForTesting
    internal var unreachable: (String) -> Unit = { Log.e(TAG, "unreachable: $it") }

    private fun act(
        app: LightcellaApp,
        read: Read,
        effect: RunQueue.Effect,
    ) {
        val work = WorkManager.getInstance(app)
        when (effect) {
            is RunQueue.Effect.Enqueue -> {
                val request =
                    backupRequest(
                        app.status,
                        effect.runIn,
                        manual = effect.kind == RunQueue.Kind.MANUAL,
                        mustCharge = effect.kind == RunQueue.Kind.FOR_CHARGER,
                    ).build()
                work.enqueueUniqueWork(BACKUP, policyOf(effect.mode), request).await()
            }

            RunQueue.Effect.Release -> {
                read.head?.let { release(app, it) }
            }

            RunQueue.Effect.CancelQueue -> {
                work.cancelUniqueWork(BACKUP).await()
            }

            is RunQueue.Effect.ArmRecheck -> {
                recheckBattery(app, policyOf(effect.mode))
            }

            RunQueue.Effect.CancelRecheck -> {
                work.cancelUniqueWork(BATTERY_RECHECK).await()
            }

            RunQueue.Effect.ScheduleJob -> {
                app.status.startByJob = scheduleUserJob(app, app.status)
            }

            RunQueue.Effect.CancelJob -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    app.getSystemService(JobScheduler::class.java).cancel(JOB_ID)
                }
            }

            RunQueue.Effect.NoteChanged -> {
                app.status.changedDuringRun = true
            }

            RunQueue.Effect.RecordBatteryStop -> {
                app.status.lastStopReason = StopReason.BATTERY
            }

            RunQueue.Effect.Proceed, is RunQueue.Effect.Finish, is RunQueue.Effect.Ignored -> {}

            is RunQueue.Effect.Unreachable -> {
                unreachable(effect.reason)
            }
        }
    }

    private fun policyOf(mode: RunQueue.Mode) =
        when (mode) {
            RunQueue.Mode.REPLACE -> ExistingWorkPolicy.REPLACE
            RunQueue.Mode.BEHIND_RUNNING -> ExistingWorkPolicy.APPEND_OR_REPLACE
        }

    /**
     * [queued] without its tag and its need for the charger. Updated, not replaced: it may have started since it was
     * read, and replacing would stop it. An update keeps the time it was queued at, so the same delay keeps the time it
     * had; on a run going, it applies to the run WorkManager makes again if it is stopped.
     */
    private fun release(
        app: LightcellaApp,
        queued: WorkInfo,
    ) {
        val delay = queued.initialDelayMillis.milliseconds
        val request = backupRequest(app.status, delay, manual = false, mustCharge = false).setId(queued.id)
        try {
            WorkManager.getInstance(app).updateWork(request.build()).get()
        } catch (e: ExecutionException) {
            Log.e(TAG, "WorkManager refused to update a run", e.cause)
        }
    }

    private fun works(
        context: Context,
        name: String,
    ): List<WorkInfo> = WorkManager.getInstance(context).getWorkInfosForUniqueWork(name).get()

    /** The work that goes next, or is going: the one not finished and not waiting for another. */
    private fun headOf(backup: List<WorkInfo>): WorkInfo? =
        backup.firstOrNull { !it.state.isFinished && it.state != WorkInfo.State.BLOCKED }

    private fun observed(
        backup: List<WorkInfo>,
        recheck: List<WorkInfo>,
    ) = RunQueue.Observed(
        head = headOf(backup)?.let { RunQueue.Head(kindOf(it), running = it.state == WorkInfo.State.RUNNING) },
        tail = backup.filter { it.state == WorkInfo.State.BLOCKED }.map(::kindOf),
        recheck =
            RunQueue.Recheck(
                pending = recheck.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED },
                running = recheck.any { it.state == WorkInfo.State.RUNNING },
            ),
    )

    private fun kindOf(work: WorkInfo) =
        when {
            MANUAL in work.tags -> RunQueue.Kind.MANUAL
            FOR_CHARGER in work.tags -> RunQueue.Kind.FOR_CHARGER
            else -> RunQueue.Kind.PLAIN
        }

    /**
     * Waits for WorkManager to have taken [this], so the next read of the queue sees it. One it could not take (its
     * database failing) is logged and passed over, as it was when nothing waited: the next change, or the weekly job,
     * queues again.
     */
    private fun Operation.await() {
        try {
            result.get()
        } catch (e: ExecutionException) {
            Log.e(TAG, "WorkManager refused a change of the queue", e.cause)
        }
    }

    private fun constraints(
        status: Status,
        manual: Boolean,
        mustCharge: Boolean,
    ) = Constraints
        .Builder()
        .setRequiredNetworkType(if (status.useMobileData) NetworkType.CONNECTED else NetworkType.UNMETERED)
        // A low battery waits, except for a run the user asked for.
        .setRequiresBatteryNotLow(!manual)
        .setRequiresCharging((status.onlyWhileCharging || mustCharge) && !manual)
        .build()
}
