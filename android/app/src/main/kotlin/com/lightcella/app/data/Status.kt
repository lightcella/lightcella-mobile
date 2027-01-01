package com.lightcella.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.work.WorkInfo
import com.lightcella.core.Waiting

/** Why a run stopped before its end, for the home screen. */
enum class StopReason {
    NETWORK,
    BATTERY,
    CHARGING,
    TIME_LIMIT,
    QUOTA,
    STANDBY,
    RESTRICTED,
    DEVICE,
    SYSTEM,

    /** The server could not be reached: the next try is the hourly one. */
    UNREACHABLE,
    ;

    companion object {
        /**
         * Why Android stopped a run, from WorkManager's or JobScheduler's code (they share their values); null when the
         * app stopped it itself (a settings change, a pause) or the user did.
         */
        fun of(code: Int): StopReason? =
            when (code) {
                WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY -> NETWORK

                WorkInfo.STOP_REASON_CONSTRAINT_BATTERY_NOT_LOW -> BATTERY

                WorkInfo.STOP_REASON_CONSTRAINT_CHARGING -> CHARGING

                WorkInfo.STOP_REASON_TIMEOUT -> TIME_LIMIT

                WorkInfo.STOP_REASON_QUOTA -> QUOTA

                WorkInfo.STOP_REASON_APP_STANDBY -> STANDBY

                WorkInfo.STOP_REASON_BACKGROUND_RESTRICTION -> RESTRICTED

                WorkInfo.STOP_REASON_DEVICE_STATE -> DEVICE

                WorkInfo.STOP_REASON_CANCELLED_BY_APP -> null

                // Stopped from Android's task manager: the user's own doing, not Android's.
                WorkInfo.STOP_REASON_USER -> null

                else -> SYSTEM
            }
    }
}

/** What the screens show and the notifications say, kept across runs. */
class Status(
    context: Context,
    /**
     * Shows or removes the notification of a problem: (problem, since, now). True when it was shown; false when it was
     * removed, or is not due yet.
     */
    private val notify: (Problem?, Long, Long) -> Boolean,
) {
    private val prefs = context.getSharedPreferences("status", Context.MODE_PRIVATE)

    /** Milliseconds since the epoch of the last run that finished with nothing left to send it could send. */
    var lastBackupAt: Long
        get() = prefs.getLong("last_backup_at", 0)
        set(value) = prefs.edit { putLong("last_backup_at", value) }

    /** When Android last let the app run (the weekly job, or a backup), in milliseconds since the epoch. */
    var aliveAt: Long
        get() = prefs.getLong("alive_at", 0)
        set(value) = prefs.edit { putLong("alive_at", value) }

    /** The server's version at its last answer to a run, for when it cannot be asked: null before the first. */
    var serverVersion: String?
        get() = prefs.getString("server_version", null)
        set(value) = prefs.edit { putString("server_version", value) }

    /** Why the last run stopped before its end; null when it did not, or the app or the user stopped it. */
    var lastStopReason: StopReason?
        get() = prefs.getString("stop_reason", null)?.let { name -> StopReason.entries.firstOrNull { it.name == name } }
        set(value) = prefs.edit { putString("stop_reason", value?.name) }

    val problem: Problem?
        get() = prefs.getString("problem", null)?.let { name -> Problem.entries.firstOrNull { it.name == name } }

    /** When [problem] was first seen, in milliseconds since the epoch. */
    val problemSince: Long
        get() = prefs.getLong("problem_since", 0)

    /**
     * Records [problem], keeping the time it started when it is the same one, else [since], and shows or removes the
     * notification for it as of [now]. A problem is shown once: dismissed, it stays so until it ends or another starts.
     */
    fun setProblem(
        problem: Problem?,
        now: Long,
        since: Long = now,
    ) {
        if (problem != this.problem) {
            prefs.edit {
                putString("problem", problem?.name)
                putLong("problem_since", since)
            }
        }
        if (problem == null) {
            notify(null, 0, now)
            prefs.edit { remove("notified") }
            return
        }
        val notice = "${problem.name} $problemSince"
        if (prefs.getString("notified", null) == notice) return
        if (notify(problem, problemSince, now)) prefs.edit { putString("notified", notice) }
    }

    /** A photo changed while a run was going, after its scan: run once more when it ends. */
    var changedDuringRun: Boolean
        get() = prefs.getBoolean("changed_during_run", false)
        set(value) = prefs.edit { putBoolean("changed_during_run", value) }

    /** The phone's photos were listed after connecting, and the folders proposed: the user's turn to choose. */
    var foldersOffered: Boolean
        get() = prefs.getBoolean("folders_offered", false)
        set(value) = prefs.edit { putBoolean("folders_offered", value) }

    /** The user chose, and started the backup or put it off: backups may run, and the home screen can show. */
    var setupDone: Boolean
        get() = prefs.getBoolean("setup_done", false)
        set(value) = prefs.edit { putBoolean("setup_done", value) }

    /** The user paused backups: nothing runs until they resume. */
    var paused: Boolean
        get() = prefs.getBoolean("paused", false)
        set(value) = prefs.edit { putBoolean("paused", value) }

    /** Back up now was tapped and its run has not started yet (it waits for Wi-Fi, say). */
    var startRequested: Boolean
        get() = prefs.getBoolean("start_requested", false)
        set(value) = prefs.edit { putBoolean("start_requested", value) }

    /** The user opened the phone's Autostart setting from its hint: no way to read it back, so it is not shown again. */
    var autostartSeen: Boolean
        get() = prefs.getBoolean(AUTOSTART_SEEN, false)
        set(value) = prefs.edit { putBoolean(AUTOSTART_SEEN, value) }

    /**
     * Calls [onChange] when a value changes, whoever changed it (the Quick Settings tile, a run). Keep the returned
     * listener for [stopListening]: Android holds it weakly.
     */
    fun listen(onChange: () -> Unit) =
        SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> onChange() }.also {
            prefs.registerOnSharedPreferenceChangeListener(it)
        }

    fun stopListening(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.unregisterOnSharedPreferenceChangeListener(listener)

    /** [startRequested] went to the user-initiated job, which does not outlive a reboot, rather than to the queue. */
    var startByJob: Boolean
        get() = prefs.getBoolean("start_by_job", false)
        set(value) = prefs.edit { putBoolean("start_by_job", value) }

    /** Runs in a row that could not read the stored password: a Keystore that fails once, or one that lost the key. */
    var keystoreFailures: Int
        get() = prefs.getInt("keystore_failures", 0)
        set(value) = prefs.edit { putInt("keystore_failures", value) }

    /** The user agreed to back up without where photos were taken, while that permission is off. */
    var withoutLocation: Boolean
        get() = prefs.getBoolean(WITHOUT_LOCATION, false)
        set(value) = prefs.edit { putBoolean(WITHOUT_LOCATION, value) }

    /** Seconds a photo waits after it was last modified before it is backed up: the same for every folder. */
    var waitSeconds: Long
        get() = prefs.getLong(WAIT_SECONDS, Waiting.DEFAULT_SECONDS)
        set(value) = prefs.edit { putLong(WAIT_SECONDS, value) }

    /** What the last run took: what was modified up to this time (seconds since the epoch). What is ready past it is new. */
    var lastRunReadyAt: Long
        get() = prefs.getLong("last_run_ready_at", 0)
        set(value) = prefs.edit { putLong("last_run_ready_at", value) }

    /** When the last run began (seconds since the epoch): a photo first seen after it is new, whatever its date. */
    var lastRunAt: Long
        get() = prefs.getLong("last_run_at", 0)
        set(value) = prefs.edit { putLong("last_run_at", value) }

    /**
     * When the next run is owed for what a run left over or could not get to (seconds since the epoch); 0 when none is.
     * Kept here, not only in the delay of the queued run, so that whatever queues a run next can take the sooner of
     * this and the time a waiting photo is ready.
     */
    var retryDueAt: Long
        get() = prefs.getLong("retry_due_at", 0)
        set(value) = prefs.edit { putLong("retry_due_at", value) }

    /** Seconds since the epoch of the last *Back up now*: what was modified before it does not wait. */
    var sentAnywayAt: Long
        get() = prefs.getLong("sent_anyway_at", 0)
        set(value) = prefs.edit { putLong("sent_anyway_at", value) }

    val waiting get() = Waiting(waitSeconds, sentAnywayAt)

    var useMobileData: Boolean
        get() = prefs.getBoolean(MOBILE_DATA, false)
        set(value) = prefs.edit { putBoolean(MOBILE_DATA, value) }

    var onlyWhileCharging: Boolean
        get() = prefs.getBoolean(ONLY_CHARGING, false)
        set(value) = prefs.edit { putBoolean(ONLY_CHARGING, value) }

    /** No run starts below this battery level (percent) unless charging, and one going stops under it; 0 for none. */
    var minBattery: Int
        get() = prefs.getInt(MIN_BATTERY, 0)
        set(value) = prefs.edit { putInt(MIN_BATTERY, value) }

    /**
     * Forgets everything about the connection, the problem and its notification included. The user's settings and
     * answers about this phone stay; whatever is not listed as one of them goes.
     */
    fun forgetConnection() {
        prefs.edit { (prefs.all.keys - SETTINGS - ANSWERS).forEach(::remove) }
        notify(null, 0, 0)
    }

    /** Puts the backup settings back to their defaults. */
    fun resetSettings() = prefs.edit { SETTINGS.forEach(::remove) }

    private companion object {
        const val WAIT_SECONDS = "wait_seconds"
        const val MOBILE_DATA = "mobile_data"
        const val ONLY_CHARGING = "only_charging"
        const val MIN_BATTERY = "min_battery"
        const val AUTOSTART_SEEN = "autostart_seen"
        const val WITHOUT_LOCATION = "without_location"

        /** What the user set for backups. */
        val SETTINGS = setOf(WAIT_SECONDS, MOBILE_DATA, ONLY_CHARGING, MIN_BATTERY)

        /** What the user answered about this phone, true whatever the server. */
        val ANSWERS = setOf(AUTOSTART_SEEN, WITHOUT_LOCATION)
    }
}
