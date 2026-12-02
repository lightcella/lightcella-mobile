package com.lightcella.app

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.work.WorkInfo

/** Something that stops backups until the user or the server's owner acts. Network and busy errors are not. */
enum class Problem(
    /**
     * Only the user can fix it, on this phone: notified at once, and no run is tried until then. The others are the
     * server owner's or Android's to fix: notified once they have lasted a day, and tried hourly meanwhile.
     */
    val fixedOnPhone: Boolean,
) {
    /** The server refused the password: deleted, or the account disabled. */
    DISCONNECTED(true),

    /** The password's expiry date has passed. */
    EXPIRED(true),

    /** The account may not upload (a viewer). */
    NOT_PERMITTED(true),

    /** The media permission was taken back. */
    NO_PERMISSION(true),

    /**
     * Where photos were taken may not be read (Android 10+), and the user has not agreed to back up without it:
     * Android would hand over copies with the location taken out, under another hash than the originals.
     */
    NO_LOCATION(true),

    /** No upload folder is set for the account, or it is gone. */
    NO_FOLDER(false),

    PAUSED(false),

    FULL(false),

    /** Not a Lightcella server any more, or one this app no longer speaks to. */
    UNSUPPORTED(false),

    /** The weekly job has not run for 15 days: the system or a battery saver stops the app. */
    STOPPED_BY_SYSTEM(false),
}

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
) {
    private val context = context.applicationContext
    private val prefs = context.getSharedPreferences("status", Context.MODE_PRIVATE)

    /** Milliseconds since the epoch of the last run that finished with nothing left to send it could send. */
    var lastBackupAt: Long
        get() = prefs.getLong("last_backup_at", 0)
        set(value) = prefs.edit { putLong("last_backup_at", value) }

    /** When the weekly job last ran, in milliseconds since the epoch. */
    var aliveAt: Long
        get() = prefs.getLong("alive_at", 0)
        set(value) = prefs.edit { putLong("alive_at", value) }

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
     * notification for it as of [now].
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
        Notifications.update(context, problem, problemSince, now)
    }

    /** A photo changed while a run was going, after its scan: run once more when it ends. */
    var changedDuringRun: Boolean
        get() = prefs.getBoolean("changed_during_run", false)
        set(value) = prefs.edit { putBoolean("changed_during_run", value) }

    /** The first scan after connecting is done and the folders are set: the home screen can show. */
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
        get() = prefs.getBoolean("autostart_seen", false)
        set(value) = prefs.edit { putBoolean("autostart_seen", value) }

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
        get() = prefs.getBoolean("without_location", false)
        set(value) = prefs.edit { putBoolean("without_location", value) }

    var useMobileData: Boolean
        get() = prefs.getBoolean("mobile_data", false)
        set(value) = prefs.edit { putBoolean("mobile_data", value) }

    var onlyWhileCharging: Boolean
        get() = prefs.getBoolean("only_charging", false)
        set(value) = prefs.edit { putBoolean("only_charging", value) }

    /** Forgets everything, the problem and its notification included. */
    fun clear() {
        prefs.edit { clear() }
        Notifications.update(context, null, 0, 0)
    }
}
