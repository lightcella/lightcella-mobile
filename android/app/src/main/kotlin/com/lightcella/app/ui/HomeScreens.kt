package com.lightcella.app.ui

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.lightcella.app.Messages
import com.lightcella.app.Problem
import com.lightcella.core.BackupRecord
import com.lightcella.core.BackupState
import com.lightcella.core.FolderRule
import kotlinx.coroutines.delay
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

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
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.refresh() }
    // Counts move while a run sends; read them again every few seconds then.
    LaunchedEffect(state.running) {
        while (state.running) {
            delay(3000)
            model.refresh()
        }
    }
    val counts = state.counts
    val backedUp = counts[BackupState.UPLOADED] ?: 0
    val waiting = counts[BackupState.PENDING] ?: 0
    val notBackedUp = (counts[BackupState.FAILED] ?: 0) + (counts[BackupState.BLOCKED] ?: 0)
    Page("Lightcella") {
        state.connection
            ?.server
            ?.toHttpUrlOrNull()
            ?.let { Muted(it.host) }
        val problem = state.problem
        when {
            problem != null -> {
                ErrorLine(Messages.problem(problem))
                when (problem) {
                    Problem.DISCONNECTED, Problem.EXPIRED, Problem.UNSUPPORTED -> {
                        SecondaryButton(
                            "Connect again",
                            onReconnect,
                        )
                    }

                    Problem.NO_PERMISSION -> {
                        SecondaryButton("Open settings") { openAppSettings(context) }
                    }

                    else -> {}
                }
            }

            state.running -> {
                Text("Backing up", style = MaterialTheme.typography.titleMedium)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }

            state.lastBackupAt > 0 -> {
                Text(
                    "Backed up " + Words.ago(state.lastBackupAt, System.currentTimeMillis()),
                    style = MaterialTheme.typography.titleMedium,
                )
            }

            else -> {
                Text("Not backed up yet", style = MaterialTheme.typography.titleMedium)
            }
        }
        Muted("${Words.count(backedUp)} backed up" + if (waiting > 0) ", ${Words.count(waiting)} waiting" else "")
        if (waiting > 0 && !state.running && problem == null) {
            val (line, details) = whenItGoes(state)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Muted(line) }
                details?.let { InfoTip(it) }
            }
        }
        if (notBackedUp > 0) {
            Row(Modifier.fillMaxWidth().clickable(onClick = onNotBackedUp).padding(vertical = 8.dp)) {
                Text(
                    "${Words.count(notBackedUp)} not backed up",
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
                Text("›", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (state.nothingChosen) {
            Row(Modifier.fillMaxWidth().clickable(onClick = onFolders).padding(vertical = 8.dp)) {
                Text(
                    "No folder is backed up. Choose folders.",
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
                Text("\u203A", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        for (hint in state.hints) HintLine(hint)
        PrimaryButton(
            "Back up now",
            model::backUpNow,
            // Only a refused password needs more than asking again.
            enabled = problem != Problem.DISCONNECTED && problem != Problem.EXPIRED,
            busy = state.running,
        )
        HorizontalDivider()
        NavRow("Folders", onFolders)
        NavRow("Settings", onSettings)
    }
}

@Composable
private fun HintLine(hint: Hint) {
    val context = LocalContext.current
    // Each line says what to change; the button opens the place where it is, or asks Android's own question.
    val (text, details, action) =
        when (hint) {
            Hint.BATTERY -> {
                Triple(
                    "Let Lightcella run in the background.",
                    "Otherwise Android may wait hours before letting Lightcella back up.",
                    "Allow",
                )
            }

            Hint.UNUSED_APPS -> {
                Triple(
                    "Turn off Pause app activity if unused.",
                    "Otherwise Android stops Lightcella, and its backups, when you do not open it for a few months.",
                    "Open settings",
                )
            }

            Hint.AUTOSTART -> {
                Triple(
                    "Turn on Autostart for Lightcella.",
                    "On this phone, apps without it do not back up after a restart. The setting may be called " +
                        "Auto-launch or Launch on startup.",
                    "Open settings",
                )
            }
        }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        InfoTip(details)
        TextButton(onClick = { openHint(context, hint) }) { Text(action) }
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

            Hint.AUTOSTART -> {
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

@Composable
private fun NavRow(
    text: String,
    onClick: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 14.dp)) {
        Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text("›", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun FoldersScreen(
    model: HomeViewModel,
    onBack: () -> Unit,
) {
    val state by model.state.collectAsState()
    Page("Folders", onBack = onBack) {
        Muted("Choose what to back up in each folder.")
        RuleRow("New folders", null, state.defaultRule, model)
        HorizontalDivider()
        for (folder in state.folders) {
            RuleRow(
                folder.name.ifEmpty { "Other" },
                "${Words.count(folder.backedUp)} of ${Words.count(folder.items)} backed up",
                state.rules[folder.id] ?: state.defaultRule,
                model,
                folder.id,
            )
        }
    }
}

@Composable
private fun RuleRow(
    name: String,
    detail: String?,
    rule: FolderRule,
    model: HomeViewModel,
    folderId: Long? = null,
) {
    var menu by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable {
                menu = true
            }.padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge)
            if (detail != null) Muted(detail)
        }
        Text(
            ruleName(rule),
            color =
                if (rule ==
                    FolderRule.Off
                ) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.primary
                },
        )
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Off") }, onClick = {
                menu = false
                model.setRule(folderId, FolderRule.Off)
            })
            DropdownMenuItem(text = { Text("From now on") }, onClick = {
                menu = false
                model.setRule(folderId, FolderRule.FromNow(System.currentTimeMillis() / 1000))
            })
            DropdownMenuItem(text = { Text("Since a date") }, onClick = {
                menu = false
                picking = true
            })
            DropdownMenuItem(text = { Text("Everything") }, onClick = {
                menu = false
                model.setRule(folderId, FolderRule.Everything)
            })
        }
    }
    if (picking) {
        val picker = rememberDatePickerState()
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    picking = false
                    // The picker gives midnight UTC of the day; the rule starts at midnight here.
                    picker.selectedDateMillis?.let {
                        val day = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()
                        model.setRule(
                            folderId,
                            FolderRule.Since(day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()),
                        )
                    }
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancel") } },
        ) { DatePicker(picker) }
    }
}

private fun ruleName(rule: FolderRule) =
    when (rule) {
        FolderRule.Off -> "Off"
        is FolderRule.FromNow -> "From now on"
        is FolderRule.Since -> "Since " + Words.day(rule.sinceMillis)
        FolderRule.Everything -> "Everything"
    }

@Composable
fun SettingsScreen(
    model: HomeViewModel,
    onBack: () -> Unit,
    onDisconnected: () -> Unit,
) {
    val state by model.state.collectAsState()
    var confirm by remember { mutableStateOf(false) }
    Page("Settings", onBack = onBack) {
        SwitchRow("Use mobile data", state.useMobileData, model::setUseMobileData)
        SwitchRow("Only while charging", state.onlyWhileCharging, model::setOnlyWhileCharging)
        HorizontalDivider()
        val connection = state.connection
        if (connection != null) {
            Muted("Server")
            Text(
                connection.server.toHttpUrlOrNull()?.host ?: connection.server,
                style = MaterialTheme.typography.bodyLarge,
            )
            if (connection.name.isNotEmpty()) {
                Muted("Name on the server")
                Text(connection.name, style = MaterialTheme.typography.bodyLarge)
            }
            Muted(
                connection.expiresAt?.let {
                    "Expires " + Words.day(it * 1000)
                }
                    ?: "Never expires",
            )
        }
        SecondaryButton("Disconnect") { confirm = true }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Disconnect this phone?") },
            text = { Text("Backups stop. Delete this phone's device password in the web app too.") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    model.disconnect(onDisconnected)
                }) { Text("Disconnect") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SwitchRow(
    text: String,
    on: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = onChange)
    }
}

@Composable
fun NotBackedUpScreen(
    model: HomeViewModel,
    onBack: () -> Unit,
) {
    val state by model.state.collectAsState()
    Page("Not backed up", onBack = onBack) {
        for (record in state.notBackedUp) {
            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Text(record.media.name, style = MaterialTheme.typography.bodyLarge)
                Muted(reason(record))
            }
        }
        SecondaryButton("Try again", model::backUpNow)
    }
}

/** The app's own words: what the server said is not shown. */
private fun reason(record: BackupRecord): String =
    when {
        record.state == BackupState.BLOCKED -> "Deleted on the server, and not uploaded again."
        record.error == "The server does not take this file type" -> "The server does not take this type of file."
        record.error == "Larger than the server accepts" -> "Larger than the server accepts."
        record.error == "Empty file" -> "Empty file."
        record.error?.startsWith("The server computed another hash") == true -> "The file arrived damaged twice."
        record.state == BackupState.FAILED -> "Failed several times. Tried again in a week."
        else -> "Will try again."
    }

/** When the waiting files go, and why not now; with details for an (i), if any. */
private fun whenItGoes(state: HomeState): Pair<String, String?> =
    when (state.waitingFor) {
        WaitingFor.WIFI -> {
            "Backs up on Wi-Fi." to "To use mobile data too, turn on Use mobile data in Settings."
        }

        WaitingFor.NETWORK -> {
            "Backs up once connected." to null
        }

        WaitingFor.CHARGING -> {
            "Backs up when charging." to "Only while charging is on in Settings."
        }

        WaitingFor.BATTERY -> {
            "Backs up once the battery is charged." to null
        }

        WaitingFor.NOTHING -> {
            when (state.stopReason) {
                // A condition that holds again now: the run goes on by itself.
                "", "network", "battery", "charging" -> {
                    "Backs up in a few minutes." to null
                }

                "restricted" -> {
                    "Android restricts Lightcella in the background." to "Allow it in the hint below."
                }

                else -> {
                    "Android stopped the backup. It goes on later." to
                        "Android limits how long apps run in the background. The backup goes on from where it stopped."
                }
            }
        }
    }
