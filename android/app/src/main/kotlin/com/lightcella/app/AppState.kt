package com.lightcella.app

import com.lightcella.app.data.Connection
import com.lightcella.app.data.Folder
import com.lightcella.app.data.Problem
import com.lightcella.app.data.StopReason
import com.lightcella.core.BackupRecord
import com.lightcella.core.BackupRunner
import com.lightcella.core.BackupState
import com.lightcella.core.FolderRule
import com.lightcella.core.Waiting

/** The most records the not-backed-up list reads. */
const val NOT_BACKED_UP_SHOWN = 200

/** What a backup waiting in the queue waits for ([com.lightcella.app.work.Scheduler.waitingFor]). */
enum class WaitingFor { WIFI, NETWORK, CHARGING, BATTERY, MINIMUM_BATTERY, NOTHING }

/** Something on the phone that holds backups back, with the setting that fixes it. */
enum class Hint { LOCATION, BATTERY, UNUSED_APPS, AUTOSTART }

/** What the screens show of the backups, as [BackupRepository] last read it. */
data class AppState(
    val connection: Connection? = null,
    val counts: Map<BackupState, Int> = emptyMap(),
    val lastBackupAt: Long = 0,
    val running: Boolean = false,
    /** The run's files done and found waiting; null while it looks for new photos. */
    val progress: BackupRunner.Progress? = null,
    val problem: Problem? = null,
    /** The server's version at the last run that reached it; null before one did. */
    val serverVersion: String? = null,
    val stopReason: StopReason? = null,
    val hints: List<Hint> = emptyList(),
    val folders: List<Folder> = emptyList(),
    val rules: Map<Long, FolderRule> = emptyMap(),
    val defaultRule: FolderRule = FolderRule.Off,
    val notBackedUp: List<BackupRecord> = emptyList(),
    /** All of them, of which [notBackedUp] holds the first [NOT_BACKED_UP_SHOWN]. */
    val notBackedUpTotal: Int = 0,
    val useMobileData: Boolean = false,
    val onlyWhileCharging: Boolean = false,
    /** The battery level (percent) under which no run goes unless charging; 0 for none. */
    val minBattery: Int = 0,
    /** Videos are backed up too, under the folder rules. */
    val videos: Boolean = true,
    /** Seconds a new photo waits before it is backed up. */
    val waitSeconds: Long = Waiting.DEFAULT_SECONDS,
    /** When the first photo that must still wait has waited enough, in seconds since the epoch; null if one is ready. */
    val sendingAt: Long? = null,
    val paused: Boolean = false,
    /** Back up now was tapped and its run has not started. */
    val starting: Boolean = false,
    val waitingFor: WaitingFor = WaitingFor.NOTHING,
    /** A pull to refresh is listing the phone's photos. */
    val refreshing: Boolean = false,
    /** Counts each read of the store, so a screen that reads more of it (a folder's grid) knows when to. */
    val readCount: Int = 0,
) {
    /** No folder is backed up, and new ones are not either: nothing will ever be sent. */
    val nothingChosen: Boolean
        get() = defaultRule == FolderRule.Off && folders.none { (rules[it.id] ?: defaultRule) != FolderRule.Off }
}
