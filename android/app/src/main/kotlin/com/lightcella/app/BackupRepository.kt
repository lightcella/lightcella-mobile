package com.lightcella.app

import android.os.Build
import android.os.PowerManager
import androidx.work.ExistingWorkPolicy
import com.lightcella.app.LightcellaApp
import com.lightcella.app.data.Connection
import com.lightcella.app.data.Folder
import com.lightcella.app.data.MediaScanner
import com.lightcella.app.data.Problem
import com.lightcella.app.work.Backup
import com.lightcella.app.work.Connections
import com.lightcella.app.work.QueueThread
import com.lightcella.app.work.Scheduler
import com.lightcella.core.BackupRecord
import com.lightcella.core.BackupRunner
import com.lightcella.core.BackupState
import com.lightcella.core.FolderRule
import com.lightcella.core.Pick
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * The backups as the screens share them: one [state], read again after each change and while a run sends, and the
 * changes the user makes. One per process ([LightcellaApp.repository]); [scope] outlives the screens, so a change
 * the user made is carried out after they leave.
 */
class BackupRepository(
    private val app: LightcellaApp,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
) {
    private val _state = MutableStateFlow(AppState())
    val state: StateFlow<AppState> = _state

    // Pause from the Quick Settings tile, while the app is on screen, shows at once.
    @Suppress("unused")
    private val statusListener = app.status.listen { if (app.status.paused != _state.value.paused) refresh() }

    /** [refresh] calls started, and the one whose read the state shows. */
    private val readsStarted = AtomicInteger()
    private var readShown = 0

    // After the fields [refresh] uses: on the main thread, the collectors run at once.
    init {
        // A run from WorkManager or from Back up now alike.
        scope.launch {
            Backup.active.collect { running ->
                _state.update { it.copy(running = running) }
                refresh()
            }
        }
        scope.launch { Backup.progress.collect { p -> _state.update { it.copy(progress = p) } } }
    }

    /** Reads the state again; with [scan], lists the phone's photos first so new ones are counted. */
    fun refresh(scan: Boolean = false): Job {
        val read = readsStarted.incrementAndGet()
        return scope.launch {
            val now = System.currentTimeMillis()
            if (scan) _state.update { it.copy(refreshing = true) }
            val loaded =
                readOrNull {
                    if (scan) Backup.scanIfIdle(app)
                    Backup.checkProblems(app, now)
                    Loaded(
                        app.credentials.load(),
                        app.store.counts(),
                        app.store.folders(),
                        app.store.rules(),
                        app.store.defaultRule(),
                        app.store.videos(),
                        app.store.notBackedUp(NOT_BACKED_UP_SHOWN),
                        app.store.notBackedUpCount(),
                        hints(),
                        Scheduler.waitingFor(app),
                        Scheduler.sendingAt(app),
                    )
                }
            // Reads overlap (a scan takes a while): one that started before the last shown is older than it. One that
            // failed leaves the screen as it was.
            if (loaded == null || read < readShown) {
                if (scan) _state.update { it.copy(refreshing = false) }
                return@launch
            }
            readShown = read
            // Only what was read: [AppState.running] is the collector's alone.
            _state.update {
                it.copy(
                    connection = loaded.connection,
                    counts = loaded.counts,
                    lastBackupAt = app.status.lastBackupAt,
                    problem = app.status.problem,
                    serverVersion = app.status.serverVersion,
                    stopReason = app.status.lastStopReason,
                    hints = loaded.hints,
                    folders = loaded.folders,
                    rules = loaded.rules,
                    defaultRule = loaded.defaultRule,
                    notBackedUp = loaded.notBackedUp,
                    notBackedUpTotal = loaded.notBackedUpTotal,
                    useMobileData = app.status.useMobileData,
                    onlyWhileCharging = app.status.onlyWhileCharging,
                    minBattery = app.status.minBattery,
                    videos = loaded.videos,
                    waitSeconds = app.status.waiting.seconds,
                    sendingAt = loaded.sendingAt,
                    paused = app.status.paused,
                    starting = app.status.startRequested,
                    waitingFor = loaded.waitingFor,
                    // The pull to refresh spins until its own scan is done, not another read's.
                    refreshing = if (scan) false else it.refreshing,
                    readCount = it.readCount + 1,
                )
            }
        }
    }

    /** The progress [refreshSent] last read the store at. */
    @Volatile
    private var sentReadAt: BackupRunner.Progress? = null

    /** During a run, only what sending changes, and only once another file is done. */
    fun refreshSent() {
        val progress = Backup.progress.value
        if (progress == sentReadAt) return
        sentReadAt = progress
        scope.launch {
            val read: (AppState) -> AppState =
                readOrNull {
                    val counts = app.store.counts()
                    val folders = app.store.folders()
                    val notBackedUp = app.store.notBackedUp(NOT_BACKED_UP_SHOWN)
                    val total = app.store.notBackedUpCount();
                    {
                        it.copy(
                            counts = counts,
                            folders = folders,
                            notBackedUp = notBackedUp,
                            notBackedUpTotal = total,
                            readCount = it.readCount + 1,
                        )
                    }
                } ?: return@launch
            _state.update(read)
        }
    }

    /**
     * [read] off the main thread; null when it failed. MediaStore and SQLite throw unchecked exceptions (an SD card
     * taken out mid-scan, a full disk), and the next read tries again.
     */
    private suspend fun <T> readOrNull(read: () -> T): T? =
        withContext(io) {
            try {
                read()
            } catch (e: CancellationException) {
                throw e
            } catch (_: RuntimeException) {
                null
            }
        }

    private class Loaded(
        val connection: Connection?,
        val counts: Map<BackupState, Int>,
        val folders: List<Folder>,
        val rules: Map<Long, FolderRule>,
        val defaultRule: FolderRule,
        val videos: Boolean,
        val notBackedUp: List<BackupRecord>,
        val notBackedUpTotal: Int,
        val hints: List<Hint>,
        val waitingFor: WaitingFor,
        val sendingAt: Long?,
    )

    /** Runs [change] off the main thread, then reads the state again. */
    private fun change(change: () -> Unit) {
        scope.launch {
            withContext(io) { change() }
            refresh()
        }
    }

    fun pause() = change { Scheduler.pause(app) }

    fun resume() = change { Scheduler.resume(app) }

    fun backUpNow() = change(::startNow)

    /** Mobile data on, then a backup now: one change, so the restart cannot cancel the backup it follows. */
    fun backUpNowOnMobileData() =
        change {
            QueueThread.run {
                app.status.useMobileData = true
                Scheduler.restart(app)
                startNow()
            }
        }

    private fun startNow() {
        // The user asks again: an answer that may have changed on the server is asked again too.
        val problem = app.status.problem
        if (problem != null && problem != Problem.DISCONNECTED && problem != Problem.EXPIRED) {
            app.status.setProblem(null, System.currentTimeMillis())
        }
        Scheduler.backupNow(app)
    }

    /** The user agreed to back up without where photos were taken, until the permission is given. */
    fun backUpWithoutLocation() =
        change {
            app.status.withoutLocation = true
            if (app.status.problem == Problem.NO_LOCATION) app.status.setProblem(null, System.currentTimeMillis())
            Scheduler.backupSoon(app, unscanned = true)
        }

    /** The Autostart setting was opened: Android cannot say whether it is on, so the hint goes. */
    fun autostartSeen() = change { app.status.autostartSeen = true }

    fun setRule(
        folderId: Long?,
        rule: FolderRule,
    ) = change {
        app.store.setRule(folderId, rule)
        Scheduler.backupSoon(app, unscanned = true)
    }

    /** Picks the items of [mediaIds] by hand, or lets them follow their folder again with null. */
    fun setPick(
        mediaIds: Set<Long>,
        pick: Pick?,
    ) = change {
        app.store.setPick(mediaIds, pick)
        Scheduler.backupSoon(app, unscanned = true)
    }

    fun setUseMobileData(on: Boolean) =
        change {
            app.status.useMobileData = on
            Scheduler.restart(app)
        }

    /** The wait before backing up, in seconds; the run queued for the old one is set again. */
    fun setWait(seconds: Long) =
        change {
            app.status.waitSeconds = seconds
            Scheduler.schedule(app, ExistingWorkPolicy.REPLACE)
        }

    /** The user asked to send what the server lacks: every photo sent is asked about again, then a run starts. */
    fun backUpWhatIsMissing() =
        change {
            // After any run in progress, which would write the old answers back.
            // Not for a phone disconnected while this waited: it has nothing to ask.
            val connected = Backup.exclusive { app.credentials.exists().also { if (it) app.store.requeueSent() } }
            if (connected) startNow()
        }

    fun setOnlyWhileCharging(on: Boolean) =
        change {
            app.status.onlyWhileCharging = on
            Scheduler.restart(app)
        }

    /** The lowest battery level (percent) a run goes at unless charging; 0 for none. The waiting run takes it. */
    fun setMinBattery(percent: Int) =
        change {
            // The same minimum confirmed again changes nothing: it must not let a run held for the charger go.
            if (app.status.minBattery != percent) {
                app.status.minBattery = percent
                Scheduler.restart(app, minimum = true)
            }
        }

    /** Whether videos are backed up: off leaves them out under any folder rule, on sends the ones the rules take in. */
    fun setVideos(on: Boolean) =
        change {
            app.store.setVideos(on)
            Scheduler.backupSoon(app, unscanned = true)
        }

    /** Set while [disconnect] waits for a run to stop: a second tap would leave the user on two connect screens. */
    private val disconnecting = AtomicBoolean(false)

    /** [Connections.forget], then [onDone] on the main thread; nothing when one is going already. */
    fun disconnect(onDone: () -> Unit) {
        if (!disconnecting.compareAndSet(false, true)) return
        scope.launch {
            withContext(io) { Connections.forget(app) }
            // A read started before this would put the old server back when it ends.
            readShown = readsStarted.incrementAndGet()
            _state.value = AppState()
            disconnecting.set(false)
            onDone()
        }
    }

    private fun hints(): List<Hint> {
        val hints = mutableListOf<Hint>()
        if (app.status.withoutLocation && !MediaScanner.canReadLocation(app)) hints += Hint.LOCATION
        val power = app.getSystemService(PowerManager::class.java)
        if (!power.isIgnoringBatteryOptimizations(app.packageName)) hints += Hint.BATTERY
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !app.packageManager.isAutoRevokeWhitelisted) {
            hints += Hint.UNUSED_APPS
        }
        // These makers stop apps that the user has not allowed to start by themselves, boot wake-ups included.
        if (Build.MANUFACTURER.lowercase() in AUTOSTART_MAKERS && !app.status.autostartSeen) hints += Hint.AUTOSTART
        return hints
    }

    private companion object {
        val AUTOSTART_MAKERS = setOf("xiaomi", "redmi", "poco", "huawei", "honor", "oppo", "realme", "oneplus", "vivo")
    }
}
