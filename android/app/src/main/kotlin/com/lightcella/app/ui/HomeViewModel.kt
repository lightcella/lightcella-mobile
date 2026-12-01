package com.lightcella.app.ui

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Observer
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.lightcella.app.Backup
import com.lightcella.app.Connection
import com.lightcella.app.Folder
import com.lightcella.app.LightcellaApp
import com.lightcella.app.MediaScanner
import com.lightcella.app.Problem
import com.lightcella.app.Scheduler
import com.lightcella.core.BackupRecord
import com.lightcella.core.BackupState
import com.lightcella.core.FolderRule
import com.lightcella.core.MediaSync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Something on the phone that holds backups back, with the setting that fixes it. */
enum class Hint { BATTERY, UNUSED_APPS, AUTOSTART }

data class HomeState(
    val connection: Connection? = null,
    val counts: Map<BackupState, Int> = emptyMap(),
    val lastBackupAt: Long = 0,
    val running: Boolean = false,
    val problem: Problem? = null,
    val stopReason: String = "",
    val hints: List<Hint> = emptyList(),
    val canReadMedia: Boolean = true,
    val folders: List<Folder> = emptyList(),
    val rules: Map<Long, FolderRule> = emptyMap(),
    val defaultRule: FolderRule = FolderRule.Off,
    val notBackedUp: List<BackupRecord> = emptyList(),
    val useMobileData: Boolean = false,
    val onlyWhileCharging: Boolean = false,
)

class HomeViewModel(
    application: Application,
) : AndroidViewModel(application) {
    private val app = application as LightcellaApp
    private val _state = MutableStateFlow(HomeState())
    val state: StateFlow<HomeState> = _state

    private val work = WorkManager.getInstance(app).getWorkInfosForUniqueWorkLiveData("backup")
    private val onWork =
        Observer<List<WorkInfo>> { infos ->
            _state.value = _state.value.copy(running = infos.orEmpty().any { it.state == WorkInfo.State.RUNNING })
            refresh()
        }

    init {
        work.observeForever(onWork)
    }

    override fun onCleared() = work.removeObserver(onWork)

    fun refresh() {
        viewModelScope.launch {
            val fresh =
                withContext(Dispatchers.IO) {
                    _state.value.copy(
                        connection = app.credentials.load(),
                        counts = app.store.counts(),
                        lastBackupAt = app.status.lastBackupAt,
                        problem = app.status.problem,
                        stopReason = app.status.lastStopReason,
                        hints = hints(app),
                        canReadMedia = Backup.canReadMedia(app),
                        folders = app.store.folders(),
                        rules = app.store.rules(),
                        defaultRule = app.store.defaultRule(),
                        notBackedUp = app.store.notBackedUp(),
                        useMobileData = app.status.useMobileData,
                        onlyWhileCharging = app.status.onlyWhileCharging,
                    )
                }
            _state.value = fresh
        }
    }

    fun backUpNow() {
        Scheduler.backupNow(app)
    }

    /**
     * After connecting: lists the phone's photos once, so the folders can be shown, and backs up the camera folders.
     * Other folders, and folders made later, are left out until the user picks them.
     */
    fun firstSetup(onReady: () -> Unit) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val scanner = MediaScanner(app)
                val now = System.currentTimeMillis() / 1000
                MediaSync(
                    app.store,
                    scanner.indexVersion(),
                    scanner.incremental,
                    now,
                ).sync(scanner.mountedVolumes(), scanner::scan)
                for (folder in app.store.folders()) {
                    if (folder.name.equals(
                            "Camera",
                            ignoreCase = true,
                        )
                    ) {
                        app.store.setRule(folder.id, FolderRule.Everything)
                    }
                }
                Scheduler.arm(app)
            }
            Scheduler.backupNow(app)
            refresh()
            onReady()
        }
    }

    fun setRule(
        folderId: Long?,
        rule: FolderRule,
    ) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { app.store.setRule(folderId, rule) }
            refresh()
        }
    }

    fun setUseMobileData(on: Boolean) {
        app.status.useMobileData = on
        reschedule()
    }

    fun setOnlyWhileCharging(on: Boolean) {
        app.status.onlyWhileCharging = on
        reschedule()
    }

    /** The waiting backup takes the new constraints. */
    private fun reschedule() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { Scheduler.backupSoon(app) }
            refresh()
        }
    }

    /** Forgets the server on this phone. The password stays valid on the server until it is deleted there. */
    fun disconnect(onDone: () -> Unit) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                Scheduler.disarm(app)
                app.credentials.clear()
                app.store.reset()
                app.status.clear()
            }
            onDone()
        }
    }

    private fun hints(context: Context): List<Hint> {
        val hints = mutableListOf<Hint>()
        val power = context.getSystemService(PowerManager::class.java)
        if (!power.isIgnoringBatteryOptimizations(context.packageName)) hints += Hint.BATTERY
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !context.packageManager.isAutoRevokeWhitelisted) {
            hints += Hint.UNUSED_APPS
        }
        // These makers stop apps that the user has not allowed to start by themselves, boot wake-ups included.
        if (Build.MANUFACTURER.lowercase() in
            setOf("xiaomi", "redmi", "poco", "huawei", "honor", "oppo", "realme", "oneplus", "vivo")
        ) {
            hints += Hint.AUTOSTART
        }
        return hints
    }
}
