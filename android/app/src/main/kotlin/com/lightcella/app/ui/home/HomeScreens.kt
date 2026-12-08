package com.lightcella.app.ui.home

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
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.lightcella.app.AppState
import com.lightcella.app.Hint
import com.lightcella.app.NOT_BACKED_UP_SHOWN
import com.lightcella.app.R
import com.lightcella.app.WaitingFor
import com.lightcella.app.data.Problem
import com.lightcella.app.data.StopReason
import com.lightcella.app.ui.common.Chevron
import com.lightcella.app.ui.common.DAY
import com.lightcella.app.ui.common.DialogButton
import com.lightcella.app.ui.common.Glyphs
import com.lightcella.app.ui.common.HOUR
import com.lightcella.app.ui.common.LinkButton
import com.lightcella.app.ui.common.ListRow
import com.lightcella.app.ui.common.MINUTE
import com.lightcella.app.ui.common.Page
import com.lightcella.app.ui.common.PrimaryButton
import com.lightcella.app.ui.common.Rows
import com.lightcella.app.ui.common.SecondaryButton
import com.lightcella.app.ui.common.StatusCard
import com.lightcella.app.ui.common.TipCard
import com.lightcella.app.ui.common.Tone
import com.lightcella.app.ui.common.Words
import com.lightcella.app.ui.common.ago
import com.lightcella.app.ui.common.appSettings
import com.lightcella.app.ui.common.appVersion
import com.lightcella.app.ui.common.openAppSettings
import com.lightcella.app.ui.common.openWebApp
import com.lightcella.app.ui.common.waitText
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
    val state by model.state.collectAsStateWithLifecycle()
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
            useMobileData = model::useMobileData,
        ),
    )
}

/** The home screen for [state]; [now] in milliseconds since the epoch. */
@Composable
fun HomeContent(
    state: AppState,
    now: Long,
    actions: HomeActions,
    modifier: Modifier = Modifier,
) {
    var confirmReconnect by rememberSaveable { mutableStateOf(false) }
    var confirmWithoutLocation by rememberSaveable { mutableStateOf(false) }
    val status = homeStatus(state, now)
    // At the largest font sizes the name would be cut off beside the switch: the switch matters more.
    Page(
        if (LocalDensity.current.fontScale > 1.5f) "" else stringResource(R.string.app_name),
        modifier = modifier,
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
                Text(stringResource(R.string.home_backup), style = MaterialTheme.typography.labelLarge)
                Switch(checked = !state.paused, onCheckedChange = null)
            }
            IconButton(onClick = actions.settings) {
                Icon(
                    Glyphs.Gear,
                    contentDescription = stringResource(R.string.common_settings),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        refreshing = state.refreshing,
        onRefresh = actions.refresh,
        onTitle = actions.openWebApp,
        titleLabel = stringResource(R.string.home_open_web_app),
        bottom = {
            when (status.action) {
                Action.BACK_UP_GOLD -> {
                    PrimaryButton(stringResource(R.string.home_back_up_now), actions.backUpNow)
                }

                Action.BACK_UP -> {
                    SecondaryButton(stringResource(R.string.home_back_up_now), actions.backUpNow)
                }

                Action.USE_MOBILE_DATA -> {
                    SecondaryButton(stringResource(R.string.home_use_mobile_data), actions.useMobileData)
                }

                Action.RESUME -> {
                    PrimaryButton(stringResource(R.string.home_resume), actions.resume)
                }

                Action.TRY_AGAIN -> {
                    PrimaryButton(stringResource(R.string.common_try_again), actions.backUpNow)
                }

                Action.RECONNECT -> {
                    PrimaryButton(stringResource(R.string.home_connect_again), { confirmReconnect = true })
                }

                Action.ALLOW_PHOTOS -> {
                    PrimaryButton(stringResource(R.string.home_allow_access), actions.allowPhotos)
                }

                Action.ALLOW_LOCATION -> {
                    PrimaryButton(stringResource(R.string.home_allow_location), actions.allowLocation)
                    LinkButton(stringResource(R.string.home_back_up_without_location)) { confirmWithoutLocation = true }
                }

                Action.ALLOW_BACKGROUND -> {
                    PrimaryButton(stringResource(R.string.home_allow_in_background), { actions.openHint(Hint.BATTERY) })
                }

                Action.CHOOSE_FOLDERS -> {
                    PrimaryButton(stringResource(R.string.home_choose_folders), actions.folders)
                }

                Action.NONE -> {}
            }
        },
    ) {
        StatusCard(
            status.icon,
            status.tone,
            status.title,
            status.line,
            details = status.details,
            progress = status.progress,
        )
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
                ListRow(
                    stringResource(R.string.common_folders),
                    line = foldersSummary(state),
                    onClick = actions.folders,
                ) { Chevron() }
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
                        stringResource(R.string.home_pull_to_refresh)
                    } else {
                        null
                    }
                }

                else -> {
                    stringResource(R.string.home_last_backup, ago(state.lastBackupAt, now))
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
            title = { Text(stringResource(R.string.home_without_location_title)) },
            text = {
                Text(stringResource(R.string.home_without_location_text))
            },
            confirmButton = {
                DialogButton(stringResource(R.string.home_without_location_confirm)) {
                    confirmWithoutLocation = false
                    actions.withoutLocation()
                }
            },
            dismissButton = { DialogButton(stringResource(R.string.common_cancel)) { confirmWithoutLocation = false } },
        )
    }
    if (confirmReconnect) {
        AlertDialog(
            onDismissRequest = { confirmReconnect = false },
            title = { Text(stringResource(R.string.home_reconnect_title)) },
            text = {
                Text(stringResource(R.string.home_reconnect_text))
            },
            confirmButton = {
                DialogButton(stringResource(R.string.home_connect_again)) {
                    confirmReconnect = false
                    actions.reconnect()
                }
            },
            dismissButton = { DialogButton(stringResource(R.string.common_cancel)) { confirmReconnect = false } },
        )
    }
}

@Composable
private fun NotBackedUpRow(
    state: AppState,
    onClick: () -> Unit,
) {
    val failed = state.counts[BackupState.FAILED] ?: 0
    val shown = state.notBackedUp.size
    ListRow(stringResource(R.string.common_not_backed_up), onClick = onClick) {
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
@Composable
private fun foldersSummary(state: AppState): String {
    val on = state.folders.filter { (state.rules[it.id] ?: state.defaultRule) != FolderRule.Off }.map { it.name }
    return when {
        on.isEmpty() -> stringResource(R.string.home_folders_none)
        on.size <= 2 -> on.joinToString(", ")
        else -> pluralStringResource(R.plurals.home_folders_more, on.size - 1, on[0], on.size - 1)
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
@Composable
private fun homeStatus(
    state: AppState,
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
                stringResource(R.string.common_backup_stopped),
                // A no-break space: the count never ends a line without the word after it.
                shortProblem(problem) +
                    if (waiting >
                        0
                    ) {
                        " · " + stringResource(R.string.home_waiting_after_problem, Words.count(waiting))
                    } else {
                        ""
                    },
                details = problemDetails(problem, state.serverVersion),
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
                stringResource(R.string.home_paused),
                if (waiting > 0) {
                    stringResource(R.string.home_waiting, Words.count(waiting))
                } else {
                    stringResource(R.string.home_nothing_waiting)
                },
                action = Action.RESUME,
            )
        }

        state.running -> {
            val p = state.progress
            if (p == null || p.total == 0) {
                HomeStatus(
                    Glyphs.Up,
                    Tone.BUSY,
                    stringResource(R.string.common_backing_up),
                    stringResource(R.string.home_looking),
                    progress = -1f,
                    action = Action.NONE,
                )
            } else {
                HomeStatus(
                    Glyphs.Up,
                    Tone.BUSY,
                    stringResource(R.string.common_backing_up),
                    stringResource(R.string.home_left_of, Words.count(p.total - p.done), Words.count(p.total)),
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
                stringResource(R.string.home_starting),
                if (state.waitingFor == WaitingFor.NOTHING) stringResource(R.string.home_in_a_moment) else line,
                details = details,
                progress = if (state.waitingFor == WaitingFor.NOTHING) -1f else null,
                // On mobile data, the one thing that helps is allowing it, as for files waiting.
                action = if (state.waitingFor == WaitingFor.WIFI) Action.USE_MOBILE_DATA else Action.NONE,
            )
        }

        state.nothingChosen -> {
            HomeStatus(
                Glyphs.Folder,
                Tone.WAITING,
                stringResource(R.string.home_nothing_backed_up),
                stringResource(R.string.home_no_folder_chosen),
                action = Action.CHOOSE_FOLDERS,
            )
        }

        waiting > 0 -> {
            val (goes, details) = whenItGoes(state)
            // Photos that must still wait: nothing else holds them, so the time is what is worth saying.
            val line =
                state.sendingAt
                    ?.takeIf { state.waitingFor == WaitingFor.NOTHING }
                    ?.let { sendingIn(it - now / 1000) } ?: goes
            HomeStatus(
                if (state.waitingFor == WaitingFor.WIFI) Glyphs.Wifi else Glyphs.Clock,
                Tone.WAITING,
                stringResource(R.string.home_waiting, Words.count(waiting)),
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
                stringResource(R.string.home_backed_up),
                ago(state.lastBackupAt, now).replaceFirstChar { it.uppercase() } +
                    " · " + pluralStringResource(R.plurals.home_files, backedUp, Words.count(backedUp)),
                action = Action.BACK_UP,
                showsLastBackup = true,
            )
        }

        else -> {
            HomeStatus(
                Glyphs.Clock,
                Tone.WAITING,
                stringResource(R.string.home_no_backup_yet),
                stringResource(R.string.home_nothing_waiting),
                action = Action.BACK_UP,
            )
        }
    }
}

/** A problem in a few words, for the card: the notification says it in a sentence. */
@Composable
private fun shortProblem(problem: Problem): String =
    when (problem) {
        Problem.DISCONNECTED -> stringResource(R.string.problem_short_disconnected)
        Problem.EXPIRED -> stringResource(R.string.problem_short_expired)
        Problem.NOT_PERMITTED -> stringResource(R.string.problem_short_not_permitted)
        Problem.NO_PERMISSION -> stringResource(R.string.problem_short_no_permission)
        Problem.NO_LOCATION -> stringResource(R.string.problem_short_no_location)
        Problem.NO_FOLDER -> stringResource(R.string.problem_short_no_folder)
        Problem.PAUSED -> stringResource(R.string.problem_short_paused)
        Problem.FULL -> stringResource(R.string.problem_short_full)
        Problem.UNSUPPORTED -> stringResource(R.string.problem_short_unsupported)
        Problem.APP_BEHIND -> stringResource(R.string.problem_short_app_behind)
        Problem.SERVER_BEHIND -> stringResource(R.string.problem_short_server_behind)
        Problem.STOPPED_BY_SYSTEM -> stringResource(R.string.problem_short_stopped_by_system)
    }

/** What the (i) of a problem says: where to fix it, and for a mismatch the versions of both sides. */
@Composable
private fun problemDetails(
    problem: Problem,
    serverVersion: String?,
): String {
    val app = appVersion(LocalContext.current)
    return when (problem) {
        Problem.APP_BEHIND -> {
            serverVersion?.let { stringResource(R.string.problem_details_app_behind_seen, app, it) }
                ?: stringResource(R.string.problem_details_app_behind, app)
        }

        Problem.SERVER_BEHIND -> {
            serverVersion?.let { stringResource(R.string.problem_details_server_behind_seen, it) }
                ?: stringResource(R.string.problem_details_server_behind)
        }

        else -> {
            stringResource(detailsRes(problem))
        }
    }
}

@StringRes
private fun detailsRes(problem: Problem): Int =
    when (problem) {
        Problem.DISCONNECTED -> R.string.problem_details_disconnected
        Problem.EXPIRED -> R.string.problem_details_expired
        Problem.NOT_PERMITTED -> R.string.problem_details_not_permitted
        Problem.NO_PERMISSION -> R.string.problem_details_no_permission
        Problem.NO_LOCATION -> R.string.problem_details_no_location
        Problem.NO_FOLDER -> R.string.problem_details_no_folder
        Problem.PAUSED -> R.string.problem_details_paused
        Problem.FULL -> R.string.problem_details_full
        Problem.UNSUPPORTED -> R.string.problem_details_unsupported
        Problem.APP_BEHIND -> R.string.problem_details_app_behind
        Problem.SERVER_BEHIND -> R.string.problem_details_server_behind
        Problem.STOPPED_BY_SYSTEM -> R.string.problem_details_stopped_by_system
    }

/** When the waiting files go, and why not now; with details for an (i), if any. */
@Composable
private fun whenItGoes(state: AppState): Pair<String, String?> {
    val (line, details) =
        when (state.waitingFor) {
            WaitingFor.WIFI -> {
                R.string.home_goes_wifi to R.string.home_goes_wifi_details
            }

            WaitingFor.NETWORK -> {
                R.string.home_goes_network to null
            }

            WaitingFor.CHARGING -> {
                R.string.home_goes_charging to R.string.home_goes_charging_details
            }

            WaitingFor.BATTERY -> {
                R.string.home_goes_battery to R.string.home_goes_battery_details
            }

            WaitingFor.MINIMUM_BATTERY -> {
                R.string.home_goes_battery to R.string.home_goes_minimum_details
            }

            WaitingFor.NOTHING -> {
                when (state.stopReason) {
                    // A condition that holds again now: the run goes on by itself.
                    null, StopReason.NETWORK, StopReason.BATTERY, StopReason.CHARGING -> R.string.home_goes_soon to null

                    StopReason.UNREACHABLE -> R.string.home_goes_unreachable to R.string.home_goes_unreachable_details

                    StopReason.RESTRICTED -> R.string.home_goes_restricted to R.string.home_goes_restricted_details

                    else -> R.string.home_goes_stopped to R.string.home_goes_stopped_details
                }
            }
        }
    return stringResource(line) to details?.let { stringResource(it) }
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
                stringResource(R.string.hint_battery_title),
                stringResource(R.string.hint_battery_text),
                stringResource(R.string.hint_allow),
                onAction,
            )
        }

        Hint.UNUSED_APPS -> {
            TipCard(
                stringResource(R.string.hint_unused_title),
                stringResource(R.string.hint_unused_text),
                stringResource(R.string.hint_phone_settings),
                onAction,
            )
        }

        Hint.LOCATION -> {
            TipCard(
                stringResource(R.string.hint_location_title),
                stringResource(R.string.hint_location_text),
                stringResource(R.string.hint_allow),
                onAction,
            )
        }

        Hint.AUTOSTART -> {
            TipCard(
                stringResource(R.string.hint_autostart_title),
                stringResource(R.string.hint_autostart_text),
                stringResource(R.string.hint_phone_settings),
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
                appSettings(context)
            }
        }
    try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        // Some makers leave these screens out.
        openAppSettings(context)
    }
}

/** "Sending in 12 minutes", rounded up to the unit it is said in so that it never says a moment too early. */
@Composable
private fun sendingIn(seconds: Long): String {
    if (seconds < MINUTE) return stringResource(R.string.home_sending_in_a_moment)
    val unit =
        if (seconds < HOUR) {
            MINUTE
        } else if (seconds < DAY) {
            HOUR
        } else {
            DAY
        }
    return stringResource(R.string.home_sending_in, waitText(-Math.floorDiv(-seconds, unit) * unit))
}
