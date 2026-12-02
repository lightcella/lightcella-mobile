package com.lightcella.app.ui

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lightcella.app.Backup
import com.lightcella.app.Connection
import com.lightcella.app.Folder
import com.lightcella.app.LightcellaApp
import com.lightcella.app.MediaScanner
import com.lightcella.app.Notifications
import com.lightcella.app.Problem
import com.lightcella.app.Scheduler
import com.lightcella.core.BackupRecord
import com.lightcella.core.BackupRunner
import com.lightcella.core.BackupState
import com.lightcella.core.FolderRule
import com.lightcella.core.MediaSync
import com.lightcella.core.Pick
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Something on the phone that holds backups back, with the setting that fixes it. */
enum class Hint { LOCATION, BATTERY, UNUSED_APPS, AUTOSTART }

/** What the next run waits for, when files are waiting and nothing runs. */
enum class WaitingFor { WIFI, NETWORK, CHARGING, BATTERY, NOTHING }

data class HomeState(
    val connection: Connection? = null,
    val counts: Map<BackupState, Int> = emptyMap(),
    val lastBackupAt: Long = 0,
    val running: Boolean = false,
    /** The run's files done and found waiting; null while it looks for new photos. */
    val progress: BackupRunner.Progress? = null,
    val problem: Problem? = null,
    val stopReason: String = "",
    val hints: List<Hint> = emptyList(),
    val folders: List<Folder> = emptyList(),
    val rules: Map<Long, FolderRule> = emptyMap(),
    val defaultRule: FolderRule = FolderRule.Off,
    val notBackedUp: List<BackupRecord> = emptyList(),
    val useMobileData: Boolean = false,
    val onlyWhileCharging: Boolean = false,
    val paused: Boolean = false,
    /** Back up now was tapped and its run has not started. */
    val starting: Boolean = false,
    val waitingFor: WaitingFor = WaitingFor.NOTHING,
    /** A pull to refresh is listing the phone's photos. */
    val refreshing: Boolean = false,
) {
    /** No folder is backed up, and new ones are not either: nothing will ever be sent. */
    val nothingChosen: Boolean
        get() = defaultRule == FolderRule.Off && folders.none { (rules[it.id] ?: defaultRule) != FolderRule.Off }
}

class HomeViewModel(
    application: Application,
) : AndroidViewModel(application) {
    private val app = application as LightcellaApp
    private val _state = MutableStateFlow(HomeState())
    val state: StateFlow<HomeState> = _state
    private var setup: Job? = null
    private val _ready = MutableStateFlow(false)

    /** The first setup is done: the home screen can show. */
    val ready: StateFlow<Boolean> = _ready

    private val _folder = MutableStateFlow<FolderView?>(null)

    /** The grid of the folder last opened, read again with the rest by [refresh] while it is open. */
    val folder: StateFlow<FolderView?> = _folder
    private var openFolderId: Long? = null
    private var folderLoad: Job? = null

    /** The items selected in the open folder: here, so that it outlives a rotation however large it is. */
    val selection = mutableStateOf(emptySet<Long>())
    private var selectionFolderId: Long? = null

    // Pause from the Quick Settings tile, while the app is on screen, shows at once.
    private val statusListener = app.status.listen { if (app.status.paused != _state.value.paused) refresh() }

    override fun onCleared() = app.status.stopListening(statusListener)

    init {
        // A run from WorkManager or from Back up now alike.
        viewModelScope.launch {
            Backup.active.collect { running ->
                _state.update { it.copy(running = running) }
                refresh()
            }
        }
        viewModelScope.launch { Backup.progress.collect { p -> _state.update { it.copy(progress = p) } } }
    }

    /** Reads the state again; with [scan], lists the phone's photos first so new ones are counted. */
    fun refresh(scan: Boolean = false) {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            if (scan) _state.update { it.copy(refreshing = true) }
            val loaded =
                withContext(Dispatchers.IO) {
                    if (scan) Backup.scanIfIdle(app)
                    checkProblems(now)
                    Loaded(
                        app.credentials.load(),
                        app.store.counts(),
                        app.store.folders(),
                        app.store.rules(),
                        app.store.defaultRule(),
                        app.store.notBackedUp(),
                        hints(app),
                        waitingFor(),
                    )
                }
            loadFolder()
            // Only what was read: [HomeState.running] is the collector's alone.
            _state.update {
                it.copy(
                    connection = loaded.connection,
                    counts = loaded.counts,
                    lastBackupAt = app.status.lastBackupAt,
                    problem = app.status.problem,
                    stopReason = app.status.lastStopReason,
                    hints = loaded.hints,
                    folders = loaded.folders,
                    rules = loaded.rules,
                    defaultRule = loaded.defaultRule,
                    notBackedUp = loaded.notBackedUp,
                    useMobileData = app.status.useMobileData,
                    onlyWhileCharging = app.status.onlyWhileCharging,
                    paused = app.status.paused,
                    starting = app.status.startRequested,
                    waitingFor = loaded.waitingFor,
                    refreshing = false,
                )
            }
        }
    }

    /** The progress [refreshSent] last read the store at. */
    private var sentReadAt: BackupRunner.Progress? = null

    /** During a run, only what sending changes, and only once another file is done. */
    fun refreshSent() {
        val progress = Backup.progress.value
        if (progress == sentReadAt) return
        sentReadAt = progress
        viewModelScope.launch {
            val (counts, folders, notBackedUp) =
                withContext(Dispatchers.IO) { Triple(app.store.counts(), app.store.folders(), app.store.notBackedUp()) }
            loadFolder()
            _state.update { it.copy(counts = counts, folders = folders, notBackedUp = notBackedUp) }
        }
    }

    fun pause() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { Scheduler.pause(app) }
            refresh()
        }
    }

    fun resume() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { Scheduler.resume(app) }
            refresh()
        }
    }

    /** What the queue's constraints wait for now, as the phone stands. */
    private fun waitingFor(): WaitingFor {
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

    private class Loaded(
        val connection: Connection?,
        val counts: Map<BackupState, Int>,
        val folders: List<Folder>,
        val rules: Map<Long, FolderRule>,
        val defaultRule: FolderRule,
        val notBackedUp: List<BackupRecord>,
        val hints: List<Hint>,
        val waitingFor: WaitingFor,
    )

    /**
     * Problems the user fixes on the phone, looked at whenever the app comes to the front: access to the photos, given
     * back, ends its problem at once; and the weekly job's silence is noticed here, where it can be.
     */
    private fun checkProblems(now: Long) {
        val status = app.status
        // Before connecting there is nothing to back up, and no problem to tell about.
        if (!app.credentials.exists() || !status.setupDone) return
        val canRead = Backup.canReadMedia(app)
        val location = Backup.canReadLocation(app)
        // Allowed again: should it be taken back later, the user is asked again.
        if (location && status.withoutLocation) status.withoutLocation = false
        when {
            !canRead && status.problem == null -> {
                status.setProblem(Problem.NO_PERMISSION, now)
                Notifications.update(app, Problem.NO_PERMISSION, now, now)
            }

            canRead && status.problem == Problem.NO_PERMISSION -> {
                status.setProblem(null, now)
                Notifications.update(app, null, now, now)
                Scheduler.backupSoon(app)
            }

            canRead && !location && !status.withoutLocation && status.problem == null -> {
                status.setProblem(Problem.NO_LOCATION, now)
                Notifications.update(app, Problem.NO_LOCATION, now, now)
            }

            (location || status.withoutLocation) && status.problem == Problem.NO_LOCATION -> {
                status.setProblem(null, now)
                Notifications.update(app, null, now, now)
                Scheduler.backupSoon(app)
            }

            else -> {}
        }
        // 15 days without the weekly job, on a phone that has been on for more than a day (not just back from a trip).
        val alive = status.aliveAt
        // A run since (runs record it too) shows Android lets the app run again.
        if (status.problem == Problem.STOPPED_BY_SYSTEM && now - alive <= 15 * DAY_MILLIS) {
            status.setProblem(null, now)
            Notifications.update(app, null, now, now)
        }
        if (alive == 0L) {
            status.aliveAt = now
        } else if (now - alive > 15 * DAY_MILLIS && SystemClock.elapsedRealtime() > DAY_MILLIS &&
            status.problem == null
        ) {
            status.setProblem(Problem.STOPPED_BY_SYSTEM, now - DAY_MILLIS)
            Notifications.update(app, Problem.STOPPED_BY_SYSTEM, now - DAY_MILLIS, now)
        }
    }

    fun backUpNow() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                // The user asks again: an answer that may have changed on the server is asked again too.
                val problem = app.status.problem
                if (problem != null && problem != Problem.DISCONNECTED && problem != Problem.EXPIRED) {
                    app.status.setProblem(null, System.currentTimeMillis())
                }
            }
            Scheduler.backupNow(app)
            refresh()
        }
    }

    /**
     * After connecting: lists the phone's photos once, so the folders can be shown, and backs up the camera folders.
     * Other folders, and folders made later, are left out until the user picks them. Runs once, however often asked.
     */
    fun firstSetup() {
        if (setup?.isActive == true || _ready.value) return
        setup =
            viewModelScope.launch {
                withContext(Dispatchers.IO) {
                    if (!app.status.setupDone) {
                        val scanner = MediaScanner(app)
                        val now = System.currentTimeMillis() / 1000
                        MediaSync(app.store, scanner.indexVersion(), scanner.generations, now)
                            .sync(scanner.mountedVolumes(), scanner::scan)
                        for (folder in app.store.folders()) {
                            if (folder.name.equals("Camera", ignoreCase = true)) {
                                app.store.setRule(folder.id, FolderRule.Everything)
                            }
                        }
                        app.status.setupDone = true
                        Scheduler.arm(app)
                    }
                    // Here, not after: leaving the screen cancels what follows, and the first backup must start.
                    // The user-initiated job is refused if the user left meanwhile; the queue backs up then.
                    Scheduler.backupNow(app)
                }
                refresh()
                _ready.value = true
            }
    }

    /** The user agreed to back up without where photos were taken, until the permission is given. */
    fun backUpWithoutLocation() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val now = System.currentTimeMillis()
                app.status.withoutLocation = true
                if (app.status.problem == Problem.NO_LOCATION) {
                    app.status.setProblem(null, now)
                    Notifications.update(app, null, now, now)
                }
            }
            Scheduler.backupSoon(app)
            refresh()
        }
    }

    /** The Autostart setting was opened: Android cannot say whether it is on, so the hint goes. */
    fun autostartSeen() {
        app.status.autostartSeen = true
        refresh()
    }

    fun setRule(
        folderId: Long?,
        rule: FolderRule,
    ) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { app.store.setRule(folderId, rule) }
            Scheduler.backupSoon(app)
            refresh()
        }
    }

    fun openFolder(folderId: Long) {
        if (folderId != selectionFolderId) selection.value = emptySet()
        selectionFolderId = folderId
        openFolderId = folderId
        loadFolder()
    }

    /**
     * The screen of [folderId] is gone: its grid is no longer read again. A screen leaving goes after the next one
     * came, so this does nothing once another folder is open.
     */
    fun closeFolder(folderId: Long) {
        if (openFolderId != folderId) return
        openFolderId = null
        folderLoad?.cancel()
    }

    /** Reads the open folder's grid; a read still going is dropped, so an older grid cannot replace a newer one. */
    private fun loadFolder() {
        val folderId = openFolderId ?: return
        folderLoad?.cancel()
        folderLoad =
            viewModelScope.launch {
                val view =
                    withContext(Dispatchers.IO) {
                        val rule = app.store.rules()[folderId] ?: app.store.defaultRule()
                        folderView(folderId, app.store.folderItems(folderId), rule)
                    }
                _folder.value = view
            }
    }

    /** Picks the items of [mediaIds] by hand, or lets them follow their folder again with null. */
    fun setPick(
        mediaIds: Set<Long>,
        pick: Pick?,
    ) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { app.store.setPick(mediaIds, pick) }
            Scheduler.backupSoon(app)
            refresh()
        }
    }

    fun setUseMobileData(on: Boolean) {
        app.status.useMobileData = on
        Scheduler.restart(app)
        refresh()
    }

    fun setOnlyWhileCharging(on: Boolean) {
        app.status.onlyWhileCharging = on
        Scheduler.restart(app)
        refresh()
    }

    /** Set while [disconnect] waits for a run to stop: a second tap would leave the user on two connect screens. */
    private var disconnecting = false

    /** Forgets the server on this phone. The password stays valid on the server until it is deleted there. */
    fun disconnect(onDone: () -> Unit) {
        if (disconnecting) return
        disconnecting = true
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                Scheduler.disarm(app)
                // After any run in progress has stopped writing to the store.
                Backup.exclusive {
                    app.credentials.clear()
                    app.store.reset()
                    app.status.clear()
                    // Connecting again sets the phone up again.
                    _ready.value = false
                }
                Notifications.update(app, null, 0, 0)
            }
            disconnecting = false
            onDone()
        }
    }

    private fun hints(context: Context): List<Hint> {
        val hints = mutableListOf<Hint>()
        if (app.status.withoutLocation && !Backup.canReadLocation(app)) hints += Hint.LOCATION
        val power = context.getSystemService(PowerManager::class.java)
        if (!power.isIgnoringBatteryOptimizations(context.packageName)) hints += Hint.BATTERY
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !context.packageManager.isAutoRevokeWhitelisted) {
            hints += Hint.UNUSED_APPS
        }
        // These makers stop apps that the user has not allowed to start by themselves, boot wake-ups included.
        if (Build.MANUFACTURER.lowercase() in AUTOSTART_MAKERS && !app.status.autostartSeen) hints += Hint.AUTOSTART
        return hints
    }

    private companion object {
        const val DAY_MILLIS = 24 * 3600 * 1000L
        val AUTOSTART_MAKERS = setOf("xiaomi", "redmi", "poco", "huawei", "honor", "oppo", "realme", "oneplus", "vivo")
    }
}
