package com.lightcella.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Network
import android.os.Build
import android.os.SystemClock
import com.lightcella.core.BackupRunner
import com.lightcella.core.BackupState
import com.lightcella.core.MediaSync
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
    PENDING,

    /** Stopped by the system: WorkManager's own retry applies. */
    STOPPED,

    /** Another run held the files for over a minute. */
    BUSY,

    /** Waiting for the user or the server's owner; a run would only meet the same answer. */
    BLOCKED,
}

/**
 * One backup run: reach the server, scan MediaStore, send what is pending. Runs of the WorkManager worker and of the
 * user-initiated job share this, and only one goes at a time in the process. A second one waits a minute, time enough
 * for a run that was asked to stop to end; a run that is still going after that is doing the work, and it leaves.
 */
object Backup {
    /** [Status.lastStopReason] when the server could not be reached: the next try is the hourly one. */
    const val UNREACHABLE = "unreachable"

    /** Hourly runs in a row that may fail to read the password before the phone is told to connect again. */
    private const val KEYSTORE_TRIES = 24
    private const val DAY_MILLIS = 24 * 3600 * 1000L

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
        if (status.paused) return RunOutcome.BLOCKED
        if (!running.tryLock(1, TimeUnit.MINUTES)) return RunOutcome.BUSY
        status.startRequested = false
        // Whatever stopped the last run is over: this one goes.
        status.lastStopReason = ""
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
     * Lists what changed in MediaStore, so the screens count new photos before a run does. Skipped while a run is
     * going: it is listing them itself.
     */
    fun scanIfIdle(context: Context) {
        if (!running.tryLock()) return
        val app = context.applicationContext as LightcellaApp
        try {
            if (!canReadMedia(app) || !app.status.setupDone) return
            val before = app.store.count(BackupState.PENDING)
            val scanner = MediaScanner(app)
            MediaSync(app.store, scanner.indexVersion(), scanner.generations, System.currentTimeMillis() / 1000)
                .sync(scanner.mountedVolumes(), scanner::scan)
            // New photos it found (taken while the phone kept the app from running) need a run. Not when Back up
            // now is on its way, nor when the server already said no; and never in place of a run already queued.
            val status = app.status
            if (app.store.count(BackupState.PENDING) > before && !status.startRequested &&
                status.problem?.urgent != true
            ) {
                Scheduler.ensureScheduled(app)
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
            if (!app.credentials.exists()) return RunOutcome.BLOCKED
            status.keystoreFailures += 1
            return if (status.keystoreFailures >=
                KEYSTORE_TRIES
            ) {
                problem(app, Problem.DISCONNECTED)
            } else {
                RunOutcome.PENDING
            }
        }
        status.keystoreFailures = 0
        val now = System.currentTimeMillis()
        if (!canReadMedia(context)) return problem(app, Problem.NO_PERMISSION)
        if (!canReadLocation(context) && !status.withoutLocation) return problem(app, Problem.NO_LOCATION)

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
        val runner =
            BackupRunner(store, scanner, client, connection.id, clock = {
                System.currentTimeMillis() / 1000
            }, shouldStop = { stop.stopped }, onProgress = { _progress.value = it })

        return try {
            // The server first: a run where it cannot be reached costs one request, not a scan.
            val info = client.connect()
            MediaSync(
                store,
                scanner.indexVersion(),
                scanner.generations,
                now / 1000,
            ).sync(scanner.mountedVolumes(), scanner::scan)
            val finished = runner.run(info, recheckBlocked = stop.manual)
            status.setProblem(null, now)
            when {
                !finished -> {
                    RunOutcome.STOPPED
                }

                (store.counts()[BackupState.PENDING] ?: 0) > 0 -> {
                    RunOutcome.PENDING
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
            status.lastStopReason = UNREACHABLE
            RunOutcome.PENDING
        } catch (e: UploadException) {
            when (e) {
                is UploadException.AuthRefused -> {
                    val expired = connection.expiresAt?.let { it * 1000 <= now } == true
                    problem(app, if (expired) Problem.EXPIRED else Problem.DISCONNECTED)
                }

                is UploadException.NotPermitted -> {
                    problem(app, Problem.NOT_PERMITTED)
                }

                is UploadException.StorageFull -> {
                    problem(app, Problem.FULL)
                }

                is UploadException.UnsupportedServer -> {
                    problem(app, Problem.UNSUPPORTED)
                }

                is UploadException.DestinationUnavailable -> {
                    problem(app, if (e.reason == "uploads_paused") Problem.PAUSED else Problem.NO_FOLDER)
                }

                // Busy, or refusals that ended the run: the server may answer otherwise in an hour.
                else -> {
                    RunOutcome.PENDING
                }
            }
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
        return if (problem.urgent) RunOutcome.BLOCKED else RunOutcome.PENDING
    }

    /**
     * Problems the user fixes on the phone, looked at whenever the app comes to the front: access to the photos, given
     * back, ends its problem at once; and the weekly job's silence is noticed here, where it can be. The home screen
     * calls it whenever the app comes to the front.
     */
    fun checkProblems(
        app: LightcellaApp,
        now: Long,
    ) {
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
            }

            canRead && status.problem == Problem.NO_PERMISSION -> {
                status.setProblem(null, now)
                Scheduler.backupSoon(app)
            }

            canRead && !location && !status.withoutLocation && status.problem == null -> {
                status.setProblem(Problem.NO_LOCATION, now)
            }

            (location || status.withoutLocation) && status.problem == Problem.NO_LOCATION -> {
                status.setProblem(null, now)
                Scheduler.backupSoon(app)
            }

            else -> {}
        }
        // 15 days without the weekly job, on a phone that has been on for more than a day (not just back from a trip).
        val alive = status.aliveAt
        // A run since (runs record it too) shows Android lets the app run again.
        if (status.problem == Problem.STOPPED_BY_SYSTEM && now - alive <= 15 * DAY_MILLIS) {
            status.setProblem(null, now)
        }
        if (alive == 0L) {
            status.aliveAt = now
        } else if (now - alive > 15 * DAY_MILLIS && SystemClock.elapsedRealtime() > DAY_MILLIS &&
            status.problem == null
        ) {
            status.setProblem(Problem.STOPPED_BY_SYSTEM, now, since = now - DAY_MILLIS)
        }
    }

    /** Whether the original bytes can be read, location included; always below Android 10, which has no such permission. */
    fun canReadLocation(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun canReadMedia(context: Context): Boolean {
        val needed =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
            } else {
                listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        return needed.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    }
}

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
