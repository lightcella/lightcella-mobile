package com.lightcella.app.work

import android.content.Context
import android.net.Network
import android.os.Build
import android.os.SystemClock
import androidx.work.ExistingWorkPolicy
import com.lightcella.app.LightcellaApp
import com.lightcella.app.data.MediaScanner
import com.lightcella.app.data.Problem
import com.lightcella.app.data.StopReason
import com.lightcella.core.BackupRunner
import com.lightcella.core.BackupState
import com.lightcella.core.RunRetries
import com.lightcella.core.StoppableCalls
import com.lightcella.core.UploadClient
import com.lightcella.core.UploadException
import com.lightcella.core.lightcellaHttpClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/** How a run ended, for the scheduler. */
enum class RunOutcome {
    /** Nothing left to send now. */
    DONE,

    /** Files are waiting: try again in an hour. */
    RETRY_LATER,

    /** Stopped by the system: WorkManager's own retry applies. */
    STOPPED,

    /** Another run held the files for over a minute. */
    BUSY,

    /** Waiting for the user (paused, disconnected, a problem only they can fix); a run would only meet the same answer. */
    NEEDS_USER,
}

/**
 * One backup run: reach the server, scan MediaStore, send what is pending. Runs of the WorkManager worker and of the
 * user-initiated job share this, and only one goes at a time in the process. A second one waits a minute, time enough
 * for a run that was asked to stop to end; a run that is still going after that is doing the work, and it leaves.
 */
object Backup {
    /** Hourly runs in a row that may fail to read the password before the phone is told to connect again. */
    private const val KEYSTORE_TRIES = 24

    private val running = ReentrantLock()
    private val _active = MutableStateFlow(false)

    /** Whether a run is going in this process, whichever started it: the home screen shows it. */
    val active: StateFlow<Boolean> = _active

    private val _progress = MutableStateFlow<BackupRunner.Progress?>(null)

    /** How far the run going is in sending what it found waiting; null while it looks for new photos, or none runs. */
    val progress: StateFlow<BackupRunner.Progress?> = _progress

    fun run(
        context: Context,
        network: Network?,
        stop: StopSignal,
    ): RunOutcome {
        val status = (context.applicationContext as LightcellaApp).status
        if (status.paused) return RunOutcome.NEEDS_USER
        if (!running.tryLock(1, TimeUnit.MINUTES)) return RunOutcome.BUSY
        status.startRequested = false
        // Whatever stopped the last run is over: this one goes.
        status.lastStopReason = null
        // A run is proof that Android lets the app run: what the weekly job also records.
        status.aliveAt = System.currentTimeMillis()
        _active.value = true
        try {
            return runAlone(context.applicationContext, network, stop)
        } finally {
            _progress.value = null
            _active.value = false
            running.unlock()
        }
    }

    /**
     * Lists what changed in MediaStore, so the screens count new photos before a run does, and with [schedule] queues
     * the run they need. Skipped while a run is going: it is listing them itself.
     */
    fun scanIfIdle(
        context: Context,
        schedule: Boolean = true,
    ) {
        if (!running.tryLock()) return
        val app = context.applicationContext as LightcellaApp
        try {
            // Also while the user is choosing the first folders, which a pull down lists again; an install from before
            // that screen is set up already.
            if (!MediaScanner.canRead(app) || !(app.status.foldersOffered || app.status.setupDone)) return
            val readyAt = app.status.waiting.readyAt(System.currentTimeMillis() / 1000)
            val before = app.store.count(BackupState.PENDING) to app.store.firstToRipen(readyAt)
            MediaScanner(app).sync(app.store, System.currentTimeMillis() / 1000)
            // New photos it found (taken while the phone kept the app from running), or one edited, need a run, set for when they have
            // waited enough. Not when Back up now is on its way, nor when the server already said no. Nothing new: a
            // run lost with the app's stop is queued again, but one already queued stays, as the failed files'
            // hourly retry would else be brought forward by every refresh.
            val status = app.status
            if (schedule && !status.startRequested && status.problem?.fixedOnPhone != true) {
                val after = app.store.count(BackupState.PENDING) to app.store.firstToRipen(readyAt)
                Scheduler.schedule(app, if (after != before) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP)
            }
        } finally {
            running.unlock()
        }
    }

    /** Runs [block] with no backup run going, as forgetting the connection needs. */
    fun <T> exclusive(block: () -> T): T {
        running.lock()
        try {
            return block()
        } finally {
            running.unlock()
        }
    }

    private fun runAlone(
        context: Context,
        network: Network?,
        stop: StopSignal,
    ): RunOutcome {
        val app = context as LightcellaApp
        val status = app.status
        // A Keystore that fails now and then: the hourly retry tries again. One that keeps failing for a day has
        // lost the key, and the phone must connect again.
        val connection = app.credentials.load()
        if (connection == null) {
            if (!app.credentials.exists()) return RunOutcome.NEEDS_USER
            status.keystoreFailures += 1
            return if (status.keystoreFailures >=
                KEYSTORE_TRIES
            ) {
                problem(app, Problem.DISCONNECTED)
            } else {
                RunOutcome.RETRY_LATER
            }
        }
        status.keystoreFailures = 0
        val now = System.currentTimeMillis()
        if (!MediaScanner.canRead(context)) return problem(app, Problem.NO_PERMISSION)
        if (!MediaScanner.canReadLocation(context) && !status.withoutLocation) return problem(app, Problem.NO_LOCATION)

        val http =
            lightcellaHttpClient()
                .apply {
                    // Bound to the network the run was started for, so a phone that moves from Wi-Fi to mobile
                    // data mid-run does not carry on over a network the user did not allow.
                    if (network != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        socketFactory(network.socketFactory)
                        dns(
                            object : Dns {
                                override fun lookup(hostname: String): List<InetAddress> =
                                    network.getAllByName(hostname).toList()
                            },
                        )
                    }
                }.build()
        val calls = StoppableCalls(http) { stop.stopped }
        stop.onStop = calls::cancel
        val retries = RunRetries(shouldStop = { stop.stopped })
        val client =
            UploadClient(
                connection.server.toHttpUrl(),
                connection.password,
                calls,
                retries,
                shouldStop = { stop.stopped },
            )
        val scanner = MediaScanner(context)
        val store = app.store
        val readyAt = status.waiting.readyAt(now / 1000)
        status.lastRunReadyAt = readyAt
        // This run takes up what was owed; it says again at its end what it leaves.
        status.retryDueAt = 0
        val runner =
            BackupRunner(
                store,
                scanner,
                client,
                connection.id,
                clock = { System.currentTimeMillis() / 1000 },
                shouldStop = { stop.stopped },
                readyAt = readyAt,
                onProgress = { _progress.value = it },
            )

        return try {
            // The server first: a run where it cannot be reached costs one request, not a scan.
            val info = client.connect()
            status.serverVersion = info.serverVersion.ifEmpty { null }
            scanner.sync(store, now / 1000)
            val finished = runner.run(info, recheckBlocked = stop.manual)
            status.setProblem(null, now)
            when {
                !finished -> {
                    RunOutcome.STOPPED
                }

                // Photos still waiting their turn are not left over: the next run is set for when they have waited.
                store.countReady(readyAt) > 0 -> {
                    RunOutcome.RETRY_LATER
                }

                else -> {
                    status.lastBackupAt = System.currentTimeMillis()
                    RunOutcome.DONE
                }
            }
        } catch (_: CancellationException) {
            RunOutcome.STOPPED
        } catch (_: IOException) {
            // Unreachable or a lost network: never a notification, the next trigger or the hourly retry tries again.
            status.lastStopReason = StopReason.UNREACHABLE
            RunOutcome.RETRY_LATER
        } catch (e: UploadException) {
            val expired = connection.expiresAt?.let { it * 1000 <= now } == true
            // Busy, or refusals that ended the run: the server may answer otherwise in an hour.
            problemOf(e, expired)?.let { problem(app, it) } ?: RunOutcome.RETRY_LATER
        } finally {
            stop.onStop = {}
        }
    }

    private fun problem(
        app: LightcellaApp,
        problem: Problem,
    ): RunOutcome {
        val now = System.currentTimeMillis()
        app.status.setProblem(problem, now)
        // Those the server's owner fixes on the web come back by themselves: keep trying, hourly.
        return if (problem.fixedOnPhone) RunOutcome.NEEDS_USER else RunOutcome.RETRY_LATER
    }

    /**
     * Problems the user fixes on the phone, looked at each time the home screen reads the state again: access to the
     * photos, given back, ends its problem at once; and the weekly job's silence is noticed here, where it can be.
     */
    fun checkProblems(
        app: LightcellaApp,
        now: Long,
    ) {
        val status = app.status
        // Before connecting there is nothing to back up, and no problem to tell about.
        if (!app.credentials.exists() || !status.setupDone) return
        val location = MediaScanner.canReadLocation(app)
        // Allowed again: should it be taken back later, the user is asked again.
        if (location && status.withoutLocation) status.withoutLocation = false
        val checked =
            checkedProblem(
                status.problem,
                MediaScanner.canRead(app),
                location,
                status.withoutLocation,
                status.aliveAt,
                now,
                SystemClock.elapsedRealtime(),
            )
        if (checked.problem != status.problem) {
            // The weekly job's silence started a day before it shows.
            val since = if (checked.problem == Problem.STOPPED_BY_SYSTEM) now - DAY_MILLIS else now
            status.setProblem(checked.problem, now, since)
        }
        if (checked.backUp) Scheduler.backupSoon(app, unscanned = true)
        if (status.aliveAt == 0L) status.aliveAt = now
    }
}

/** The problem an upload refusal stands for; null for those the server may answer otherwise in an hour. */
internal fun problemOf(
    e: UploadException,
    /** The password's expiry date has passed. */
    expired: Boolean,
): Problem? =
    when (e) {
        is UploadException.AuthRefused -> {
            if (expired) Problem.EXPIRED else Problem.DISCONNECTED
        }

        is UploadException.NotPermitted -> {
            Problem.NOT_PERMITTED
        }

        is UploadException.StorageFull -> {
            Problem.FULL
        }

        is UploadException.UnsupportedServer -> {
            Problem.UNSUPPORTED
        }

        is UploadException.AppBehind -> {
            Problem.APP_BEHIND
        }

        is UploadException.ServerBehind -> {
            Problem.SERVER_BEHIND
        }

        is UploadException.DestinationUnavailable -> {
            val paused = e.reason == "uploads_paused"
            if (paused) Problem.PAUSED else Problem.NO_FOLDER
        }

        else -> {
            null
        }
    }

/** The problem [Backup.checkProblems] leaves; [backUp]: it ended one that stopped every run, so a run can go now. */
internal class CheckedProblem(
    val problem: Problem?,
    val backUp: Boolean,
)

/**
 * The problems the user fixes on the phone, from what it allows now: access to the photos and to where they were
 * taken. And the weekly job's silence: [aliveAt] is when it last ran (0 before it ever did), [uptime] how long the
 * phone has been on.
 */
internal fun checkedProblem(
    problem: Problem?,
    canRead: Boolean,
    location: Boolean,
    withoutLocation: Boolean,
    aliveAt: Long,
    now: Long,
    uptime: Long,
): CheckedProblem {
    var checked = problem
    var backUp = false
    when {
        !canRead && checked == null -> {
            checked = Problem.NO_PERMISSION
        }

        canRead && checked == Problem.NO_PERMISSION -> {
            checked = null
            backUp = true
        }

        canRead && !location && !withoutLocation && checked == null -> {
            checked = Problem.NO_LOCATION
        }

        (location || withoutLocation) && checked == Problem.NO_LOCATION -> {
            checked = null
            backUp = true
        }
    }
    // A run since (runs record it too) shows Android lets the app run again.
    if (checked == Problem.STOPPED_BY_SYSTEM && now - aliveAt <= SILENT_MILLIS) checked = null
    // Silent for 15 days, on a phone that has been on for more than a day (not just back from a trip).
    if (aliveAt != 0L && now - aliveAt > SILENT_MILLIS && uptime > DAY_MILLIS && checked == null) {
        checked = Problem.STOPPED_BY_SYSTEM
    }
    return CheckedProblem(checked, backUp)
}

private const val DAY_MILLIS = 24 * 3600 * 1000L

/** How long the weekly job may stay silent before the system is taken to stop the app. */
private const val SILENT_MILLIS = 15 * DAY_MILLIS

/** Set by whoever runs a backup when the system asks it to stop. [manual]: the user asked for this run. */
class StopSignal(
    val manual: Boolean,
) {
    @Volatile
    var stopped = false
        private set

    @Volatile
    var onStop: () -> Unit = {}

    fun stop() {
        stopped = true
        onStop()
    }
}
