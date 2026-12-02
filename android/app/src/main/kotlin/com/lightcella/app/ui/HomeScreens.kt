package com.lightcella.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.lightcella.app.Backup
import com.lightcella.app.Problem
import com.lightcella.core.BackupState
import com.lightcella.core.FolderRule
import kotlinx.coroutines.delay

/** What the home screen can ask for. */
class HomeActions(
    val backUpNow: () -> Unit = {},
    val pause: () -> Unit = {},
    val resume: () -> Unit = {},
    val refresh: () -> Unit = {},
    val folders: () -> Unit = {},
    val settings: () -> Unit = {},
    val notBackedUp: () -> Unit = {},
    val reconnect: () -> Unit = {},
    val allowPhotos: () -> Unit = {},
    /** Asks for where photos were taken, or opens the phone's settings once Android no longer asks. */
    val allowLocation: () -> Unit = {},
    val withoutLocation: () -> Unit = {},
    val openHint: (Hint) -> Unit = {},
    /** Opens the server's web app in the browser. */
    val openWebApp: () -> Unit = {},
    /** Turns on Use mobile data and backs up now. */
    val useMobileData: () -> Unit = {},
)

@Composable
fun HomeScreen(
    model: HomeViewModel,
    onFolders: () -> Unit,
    onSettings: () -> Unit,
    onNotBackedUp: () -> Unit,
    onReconnect: () -> Unit,
) {
    val state by model.state.collectAsState()
    val context = LocalContext.current
    val activity = LocalActivity.current
    // Android asks once or twice; after that it answers no at once, and only its settings can allow it.
    val locationAsk =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            when {
                granted -> {
                    model.refresh()
                }

                activity != null &&
                    !ActivityCompat.shouldShowRequestPermissionRationale(
                        activity,
                        Manifest.permission.ACCESS_MEDIA_LOCATION,
                    ) -> {
                    openAppSettings(context)
                }
            }
        }
    val allowLocation = {
        if (Build.VERSION.SDK_INT >=
            Build.VERSION_CODES.Q
        ) {
            locationAsk.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)
        }
    }
    // Coming back to the app looks for new photos at once, so the count is right without a run.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.refresh(scan = true) }
    // Counts move while a run sends; read them again every few seconds then, while the app is in front.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(state.running, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (state.running) {
                delay(3000)
                model.refreshSent()
            }
        }
    }
    HomeContent(
        state,
        System.currentTimeMillis(),
        HomeActions(
            backUpNow = model::backUpNow,
            pause = model::pause,
            resume = model::resume,
            refresh = { model.refresh(scan = true) },
            folders = onFolders,
            settings = onSettings,
            notBackedUp = onNotBackedUp,
            reconnect = onReconnect,
            allowPhotos = { openAppSettings(context) },
            allowLocation = allowLocation,
            withoutLocation = model::backUpWithoutLocation,
            openHint = {
                when (it) {
                    Hint.LOCATION -> allowLocation()
                    else -> openHint(context, it)
                }
                if (it == Hint.AUTOSTART) model.autostartSeen()
            },
            openWebApp = { state.connection?.let { openWebApp(context, it.server) } },
            useMobileData = {
                model.setUseMobileData(true)
                model.backUpNow()
            },
        ),
    )
}

/** The home screen for [state]; [now] in milliseconds since the epoch. */
@Composable
fun HomeContent(
    state: HomeState,
    now: Long,
    actions: HomeActions,
) {
    var confirmReconnect by rememberSaveable { mutableStateOf(false) }
    var confirmWithoutLocation by rememberSaveable { mutableStateOf(false) }
    val status = homeStatus(state, now)
    // At the largest font sizes the name would be cut off beside the switch: the switch matters more.
    Page(
        if (LocalDensity.current.fontScale > 1.5f) "" else "Lightcella",
        actions = {
            // On and off in one tap, from the screen people open: the same as Pause backups in Settings.
            Row(
                Modifier
                    .heightIn(min = 48.dp)
                    .toggleable(
                        value = !state.paused,
                        role = Role.Switch,
                        onValueChange = { on -> if (on) actions.resume() else actions.pause() },
                    ).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Backup", style = MaterialTheme.typography.labelLarge)
                Switch(checked = !state.paused, onCheckedChange = null)
            }
            IconButton(onClick = actions.settings) {
                Icon(Glyphs.Gear, contentDescription = "Settings", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        refreshing = state.refreshing,
        onRefresh = actions.refresh,
        onTitle = actions.openWebApp,
        titleLabel = "Open the web app",
        bottom = {
            when (status.action) {
                Action.BACK_UP_GOLD -> {
                    PrimaryButton("Back up now", actions.backUpNow)
                }

                Action.BACK_UP -> {
                    SecondaryButton("Back up now", actions.backUpNow)
                }

                Action.USE_MOBILE_DATA -> {
                    SecondaryButton("Use mobile data", actions.useMobileData)
                }

                Action.RESUME -> {
                    PrimaryButton("Resume", actions.resume)
                }

                Action.TRY_AGAIN -> {
                    PrimaryButton("Try again", actions.backUpNow)
                }

                Action.RECONNECT -> {
                    PrimaryButton("Connect again", { confirmReconnect = true })
                }

                Action.ALLOW_PHOTOS -> {
                    PrimaryButton("Allow access", actions.allowPhotos)
                }

                Action.ALLOW_LOCATION -> {
                    PrimaryButton("Allow location", actions.allowLocation)
                    LinkButton("Back up without location") { confirmWithoutLocation = true }
                }

                Action.ALLOW_BACKGROUND -> {
                    PrimaryButton("Allow in background", { actions.openHint(Hint.BATTERY) })
                }

                Action.CHOOSE_FOLDERS -> {
                    PrimaryButton("Choose folders", actions.folders)
                }

                Action.NONE -> {}
            }
        },
    ) {
        StatusCard(status.icon, status.tone, status.title, status.line, status.details, status.progress)
        // A hint the card's own button already gives is not shown twice.
        state.hints
            .firstOrNull { !(it == Hint.BATTERY && status.action == Action.ALLOW_BACKGROUND) }
            ?.let { HintCard(it) { actions.openHint(it) } }
        Rows(
            if (state.notBackedUp.isEmpty()) {
                null
            } else {
                { NotBackedUpRow(state, actions.notBackedUp) }
            },
            {
                ListRow("Folders", foldersSummary(state), onClick = actions.folders) { Chevron() }
            },
        )
        val footer =
            when {
                status.showsLastBackup -> {
                    null
                }

                // Only where pulling can help: idle, nothing waiting, never backed up.
                state.lastBackupAt == 0L -> {
                    if (status.action ==
                        Action.BACK_UP
                    ) {
                        "Pull down to look for new photos."
                    } else {
                        null
                    }
                }

                else -> {
                    "Last backup " + Words.ago(state.lastBackupAt, now)
                }
            }
        if (footer != null) {
            Text(
                footer,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    if (confirmWithoutLocation) {
        AlertDialog(
            onDismissRequest = { confirmWithoutLocation = false },
            title = { Text("Back up without location?") },
            text = {
                Text("Photos are sent without where they were taken.")
            },
            confirmButton = {
                DialogButton("Back up without") {
                    confirmWithoutLocation = false
                    actions.withoutLocation()
                }
            },
            dismissButton = { DialogButton("Cancel") { confirmWithoutLocation = false } },
        )
    }
    if (confirmReconnect) {
        AlertDialog(
            onDismissRequest = { confirmReconnect = false },
            title = { Text("Connect again?") },
            text = {
                Text("This phone forgets the server and its folder choices. Nothing is deleted on the server.")
            },
            confirmButton = {
                DialogButton("Connect again") {
                    confirmReconnect = false
                    actions.reconnect()
                }
            },
            dismissButton = { DialogButton("Cancel") { confirmReconnect = false } },
        )
    }
}

@Composable
private fun NotBackedUpRow(
    state: HomeState,
    onClick: () -> Unit,
) {
    val failed = state.counts[BackupState.FAILED] ?: 0
    val shown = state.notBackedUp.size
    ListRow("Not backed up", onClick = onClick) {
        Text(
            if (shown >= NOT_BACKED_UP_SHOWN) "${Words.count(shown)}+" else Words.count(shown),
            style = MaterialTheme.typography.labelLarge,
            // Red only for files that failed: a photo deleted on purpose in the web app is not an error.
            color = if (failed > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Chevron()
    }
}

/** The folders backed up, in a few words: "Camera, Screenshots", "Camera and 3 more", "None". */
private fun foldersSummary(state: HomeState): String {
    val on = state.folders.filter { (state.rules[it.id] ?: state.defaultRule) != FolderRule.Off }.map { it.name }
    return when {
        on.isEmpty() -> "None"
        on.size <= 2 -> on.joinToString(", ")
        else -> "${on[0]} and ${on.size - 1} more"
    }
}

private enum class Action {
    BACK_UP_GOLD,
    BACK_UP,
    USE_MOBILE_DATA,
    RESUME,
    TRY_AGAIN,
    RECONNECT,
    ALLOW_PHOTOS,
    ALLOW_LOCATION,
    ALLOW_BACKGROUND,
    CHOOSE_FOLDERS,
    NONE,
}

private class HomeStatus(
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val tone: Tone,
    val title: String,
    val line: String?,
    val details: String? = null,
    val progress: Float? = null,
    val action: Action,
    /** The card itself says when the last backup was. */
    val showsLastBackup: Boolean = false,
)

/** The one state the card shows, most pressing first, and the one action that goes with it. */
private fun homeStatus(
    state: HomeState,
    now: Long,
): HomeStatus {
    val waiting = state.counts[BackupState.PENDING] ?: 0
    val backedUp = state.counts[BackupState.UPLOADED] ?: 0
    val problem = state.problem
    return when {
        problem != null -> {
            HomeStatus(
                Glyphs.Warn,
                Tone.BAD,
                "Backup stopped",
                // A no-break space: the count never ends a line without the word after it.
                shortProblem(problem) + if (waiting > 0) " · ${Words.count(waiting)}\u00A0waiting" else "",
                details = problemDetails(problem),
                action =
                    when (problem) {
                        Problem.DISCONNECTED, Problem.EXPIRED -> Action.RECONNECT
                        Problem.NO_PERMISSION -> Action.ALLOW_PHOTOS
                        Problem.NO_LOCATION -> Action.ALLOW_LOCATION
                        Problem.STOPPED_BY_SYSTEM -> Action.ALLOW_BACKGROUND
                        else -> Action.TRY_AGAIN
                    },
            )
        }

        state.paused -> {
            HomeStatus(
                Glyphs.Pause,
                Tone.WAITING,
                "Paused",
                if (waiting > 0) "${Words.count(waiting)} waiting" else "Nothing waiting",
                action = Action.RESUME,
            )
        }

        state.running -> {
            val p = state.progress
            if (p == null || p.total == 0) {
                HomeStatus(
                    Glyphs.Up,
                    Tone.BUSY,
                    "Backing up",
                    "Looking for new photos",
                    progress = -1f,
                    action = Action.NONE,
                )
            } else {
                HomeStatus(
                    Glyphs.Up,
                    Tone.BUSY,
                    "Backing up",
                    "${Words.count(p.total - p.done)} left of ${Words.count(p.total)}",
                    progress = p.done.toFloat() / p.total,
                    action = Action.NONE,
                )
            }
        }

        state.starting -> {
            val (line, details) = whenItGoes(state)
            HomeStatus(
                Glyphs.Up,
                Tone.BUSY,
                "Starting",
                if (state.waitingFor == WaitingFor.NOTHING) "In a moment" else line,
                details = details,
                progress = if (state.waitingFor == WaitingFor.NOTHING) -1f else null,
                action = Action.NONE,
            )
        }

        state.nothingChosen -> {
            HomeStatus(
                Glyphs.Folder,
                Tone.WAITING,
                "Nothing is backed up",
                "No folder chosen",
                action = Action.CHOOSE_FOLDERS,
            )
        }

        waiting > 0 -> {
            val (line, details) = whenItGoes(state)
            HomeStatus(
                if (state.waitingFor == WaitingFor.WIFI) Glyphs.Wifi else Glyphs.Clock,
                Tone.WAITING,
                "${Words.count(waiting)} waiting",
                line,
                details = details,
                // Back up now waits for Wi-Fi too: on mobile data, the one thing that helps is allowing it.
                action = if (state.waitingFor == WaitingFor.WIFI) Action.USE_MOBILE_DATA else Action.BACK_UP_GOLD,
            )
        }

        state.lastBackupAt > 0 -> {
            HomeStatus(
                Glyphs.Check,
                Tone.GOOD,
                "Backed up",
                Words.ago(state.lastBackupAt, now).replaceFirstChar { it.uppercase() } +
                    " · ${Words.count(backedUp)} files",
                action = Action.BACK_UP,
                showsLastBackup = true,
            )
        }

        else -> {
            HomeStatus(
                Glyphs.Clock,
                Tone.WAITING,
                "No backup yet",
                "Nothing waiting",
                action = Action.BACK_UP,
            )
        }
    }
}

/** A problem in a few words, for the card: the notification says it in a sentence. */
private fun shortProblem(problem: Problem): String =
    when (problem) {
        Problem.DISCONNECTED -> "Disconnected"
        Problem.EXPIRED -> "Connection expired"
        Problem.NOT_PERMITTED -> "This account cannot upload"
        Problem.NO_PERMISSION -> "No access to photos"
        Problem.NO_LOCATION -> "Location off"
        Problem.NO_FOLDER -> "No upload folder set"
        Problem.PAUSED -> "Paused in the web app"
        Problem.FULL -> "Server full"
        Problem.UNSUPPORTED -> "Server not supported"
        Problem.STOPPED_BY_SYSTEM -> "Blocked by Android"
    }

/** What the (i) of a problem says: where to fix it. */
private fun problemDetails(problem: Problem): String? =
    when (problem) {
        Problem.DISCONNECTED -> {
            "Its device password was deleted, or the account was turned off."
        }

        Problem.EXPIRED -> {
            "Connect again to get a new device password."
        }

        Problem.NOT_PERMITTED -> {
            "Ask the server's owner to let this account upload."
        }

        Problem.NO_PERMISSION -> {
            "Allow all photos and videos for Lightcella in the phone's settings."
        }

        Problem.NO_LOCATION -> {
            "Without it, Android sends Lightcella copies with where each photo was taken removed."
        }

        Problem.NO_FOLDER -> {
            "The account has no folder for uploads, or it was removed."
        }

        Problem.PAUSED -> {
            "The server's owner paused uploads for this account."
        }

        Problem.FULL -> {
            "Free some space on the server, then tap Try again."
        }

        Problem.UNSUPPORTED -> {
            "Update the Lightcella app, or the server."
        }

        Problem.STOPPED_BY_SYSTEM -> {
            "Let Lightcella run in the background in the phone's settings."
        }
    }

/** When the waiting files go, and why not now; with details for an (i), if any. */
private fun whenItGoes(state: HomeState): Pair<String, String?> =
    when (state.waitingFor) {
        WaitingFor.WIFI -> {
            "Backs up on Wi-Fi" to "To use mobile data too, turn on Use mobile data in Settings."
        }

        WaitingFor.NETWORK -> {
            "Backs up once connected" to null
        }

        WaitingFor.CHARGING -> {
            "Backs up when charging" to "Only while charging is on in Settings."
        }

        WaitingFor.BATTERY -> {
            "Backs up once the battery is charged" to "Android holds back backups while the battery is low."
        }

        WaitingFor.NOTHING -> {
            when (state.stopReason) {
                // A condition that holds again now: the run goes on by itself.
                "", "network", "battery", "charging" -> {
                    "Backs up in a few minutes" to null
                }

                Backup.UNREACHABLE -> {
                    "Server out of reach" to
                        "Retries every hour, and when you take a photo. " +
                        "Check that the server is on and reachable from this network."
                }

                "restricted" -> {
                    "Restricted by Android" to "Allow it in the phone's battery settings."
                }

                else -> {
                    "Stopped by Android for now" to
                        "Android limits how long apps run in the background. The backup goes on from where it stopped."
                }
            }
        }
    }

@Composable
private fun HintCard(
    hint: Hint,
    onAction: () -> Unit,
) {
    // Each line says what to change; the button opens the place where it is, or asks Android's own question.
    when (hint) {
        Hint.BATTERY -> {
            TipCard(
                "Let it run in the background",
                "Otherwise Android may wait hours before letting Lightcella back up.",
                "Allow",
                onAction,
            )
        }

        Hint.UNUSED_APPS -> {
            TipCard(
                "Turn off Pause app activity if unused",
                "Otherwise Android stops Lightcella, and its backups, when you do not open it for a few months.",
                "Phone settings",
                onAction,
            )
        }

        Hint.LOCATION -> {
            TipCard(
                "Photos sent without location",
                "Allow location so the next photos keep where they were taken.",
                "Allow",
                onAction,
            )
        }

        Hint.AUTOSTART -> {
            TipCard(
                "Turn on Autostart",
                "On this phone, apps without it do not back up after a restart. The setting may be called " +
                    "Auto-launch or Launch on startup.",
                "Phone settings",
                onAction,
            )
        }
    }
}

@SuppressLint("BatteryLife")
private fun openHint(
    context: Context,
    hint: Hint,
) {
    val appDetails =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    val intent =
        when (hint) {
            // A backup app is what this dialog is for: Android asks "Let app always run in background?".
            Hint.BATTERY -> {
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.fromParts("package", context.packageName, null),
                )
            }

            Hint.UNUSED_APPS -> {
                IntentCompat.createManageUnusedAppRestrictionsIntent(context, context.packageName)
            }

            Hint.AUTOSTART, Hint.LOCATION -> {
                appDetails
            }
        }
    try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        // Some makers leave these screens out.
        context.startActivity(appDetails.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** Opens [server] in the browser, where the photos are. */
fun openWebApp(
    context: Context,
    server: String,
) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, server.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        // No browser on the phone.
    }
}

/** The most records the not-backed-up list reads. */
const val NOT_BACKED_UP_SHOWN = 200

@Composable
internal fun EmptyLine(text: String) {
    Box(Modifier.fillMaxWidth().padding(vertical = 32.dp), contentAlignment = Alignment.Center) { Muted(text) }
}

@Composable
internal fun Spaced(content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { content() }
}
