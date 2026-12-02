package com.lightcella.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.lightcella.app.Connection
import com.lightcella.app.Folder
import com.lightcella.core.BackupRecord
import com.lightcella.core.BackupState
import com.lightcella.core.FolderRule
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** Past this many folders, a search field helps find one. */
private const val SEARCH_FROM = 12

@Composable
fun FoldersScreen(
    model: HomeViewModel,
    onBack: () -> Unit,
    onOpen: (Long) -> Unit,
) {
    val state by model.state.collectAsState()
    FoldersContent(
        state,
        onBack,
        onRefresh = { model.refresh(scan = true) },
        onOpen = onOpen,
        onDefaultRule = { model.setRule(null, it) },
    )
}

/** Each folder of the phone with its latest photo and its rule; a tap opens the folder. */
@Composable
fun FoldersContent(
    state: HomeState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onOpen: (Long) -> Unit,
    onDefaultRule: (FolderRule) -> Unit,
    /** For screenshots: the choices for folders made later are open. */
    initiallyOpen: Boolean = false,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var open by rememberSaveable { mutableStateOf(initiallyOpen) }
    val ruleOf = { folder: Folder -> state.rules[folder.id] ?: state.defaultRule }
    // By name, so a folder keeps its place when its choice changes, and two of one name sit together.
    val folders =
        state.folders
            .filter {
                query.isBlank() || it.name.contains(query, ignoreCase = true) ||
                    it.path.contains(query, ignoreCase = true)
            }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, Folder::name).thenBy { it.removable })
    Page("Folders", onBack = onBack, refreshing = state.refreshing, onRefresh = onRefresh) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Muted("Choose what to back up in each folder.", Modifier.weight(1f))
            InfoTip(
                "A folder shows here once it has a photo or a video. Pull down to look again. " +
                    "Folders inside folders are listed one by one; each choice is for that folder only.",
            )
        }
        if (state.folders.size > SEARCH_FROM) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Find a folder") },
                leadingIcon = { Icon(Glyphs.Search, contentDescription = null, modifier = Modifier.size(20.dp)) },
                singleLine = true,
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (state.folders.isEmpty()) {
            EmptyLine("No photos on this phone yet.")
        } else if (folders.isEmpty()) {
            EmptyLine("No folder matches.")
        }
        Rows(
            *folders
                .map<Folder, @Composable () -> Unit> { folder ->
                    {
                        val rule = ruleOf(folder)
                        ListRow(
                            folder.name.ifEmpty { "Other" },
                            // The choice first, on the line: beside the name it squeezes it at large font sizes.
                            ruleName(rule) + " · " + folderLine(folder, rule, state.folders),
                            onClick = { onOpen(folder.id) },
                            clickLabel = "Open",
                            start = { Cover(folder) },
                        ) { Chevron() }
                    }
                }.toTypedArray(),
            {
                ListRow(
                    "New folders",
                    ruleName(state.defaultRule) + " · For folders made later",
                    onClick = { open = true },
                    clickLabel = "Change",
                    start = { Cover(null) },
                ) { Chevron() }
            },
        )
    }
    if (open) {
        RuleSheet(
            title = "New folders",
            folder = null,
            current = state.defaultRule,
            onDismiss = { open = false },
            onRule = { rule ->
                open = false
                onDefaultRule(rule)
            },
        )
    }
}

/** A folder's latest photo, so two folders of one name look different; a blank square for New folders. */
@Composable
private fun Cover(folder: Folder?) {
    val shape = RoundedCornerShape(8.dp)
    AsyncImage(
        model = folder?.cover,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier.size(48.dp).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHigh, shape),
    )
}

/**
 * "1,204 of 1,210 backed up", or "812 photos and videos" for a folder left out. Where the folder is shows only when
 * another one has its name: "SD card", "Phone", or its path when both are on the phone.
 */
private fun folderLine(
    folder: Folder,
    rule: FolderRule,
    all: List<Folder>,
): String {
    val twins = all.filter { it.name == folder.name && it.id != folder.id }
    val place =
        when {
            twins.isEmpty() -> null
            twins.any { it.removable == folder.removable } -> folder.path.ifEmpty { null }
            folder.removable -> "SD card"
            else -> "Phone"
        }
    // Without "backed up": in the list the line would wrap for it.
    return listOfNotNull(place, countLine(folder, rule).removeSuffix(" backed up")).joinToString(" · ")
}

/** "1,204 of 1,210 backed up", or "812 photos and videos" for a folder that is off; its picks are told apart. */
internal fun countLine(
    folder: Folder,
    rule: FolderRule,
): String =
    if (rule == FolderRule.Off) {
        "${Words.count(folder.items)} photos and videos"
    } else {
        "${Words.count(folder.backedUp)} of ${Words.count(folder.included)} backed up"
    }

fun ruleName(rule: FolderRule) =
    when (rule) {
        FolderRule.Off -> "Off"
        is FolderRule.FromNow -> "From now on"
        is FolderRule.Since -> "Since " + Words.day(rule.sinceMillis)
        FolderRule.Everything -> "Everything"
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RuleSheet(
    title: String,
    folder: Folder?,
    current: FolderRule,
    onDismiss: () -> Unit,
    onRule: (FolderRule) -> Unit,
) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val items = folder?.items
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Column(
            Modifier.padding(start = 20.dp, end = 20.dp, bottom = 24.dp).selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp))
            Choice(
                "Off",
                if (folder != null) "Nothing from this folder" else "Nothing from new folders",
                current == FolderRule.Off,
            ) { onRule(FolderRule.Off) }
            // For folders made later, every photo is new: From now on would be Everything.
            if (folder != null) {
                Choice(
                    "From now on",
                    "New photos only, not the ${Words.count(items ?: 0)} already here",
                    current is FolderRule.FromNow,
                ) {
                    // Set again, it would start now and leave out the photos waiting since it was first set.
                    if (current is FolderRule.FromNow) {
                        onDismiss()
                    } else {
                        onRule(
                            FolderRule.FromNow(System.currentTimeMillis() / 1000),
                        )
                    }
                }
            }
            Choice(
                if (current is FolderRule.Since) "Since " + Words.day(current.sinceMillis) else "Since a date",
                "Taken on or after a day you pick",
                current is FolderRule.Since,
            ) { picking = true }
            Choice(
                "Everything",
                if (items != null) "All ${Words.count(items)}" else "All their photos and videos",
                current == FolderRule.Everything,
            ) { onRule(FolderRule.Everything) }
        }
    }
    if (picking) {
        SinceDatePicker(
            (current as? FolderRule.Since)?.sinceMillis,
            onDismiss = { picking = false },
            onPicked = {
                picking = false
                onRule(FolderRule.Since(it))
            },
        )
    }
}

@Composable
private fun Choice(
    title: String,
    line: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A day up to today; the rule starts at midnight of that day, where the phone is. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SinceDatePicker(
    initial: Long?,
    onDismiss: () -> Unit,
    onPicked: (Long) -> Unit,
) {
    val zone = ZoneId.systemDefault()
    // The picker works in midnight UTC of each day.
    val initialUtc =
        initial?.let {
            Instant
                .ofEpochMilli(it)
                .atZone(zone)
                .toLocalDate()
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli()
        }
    val today = LocalDate.now(zone)
    val picker =
        rememberDatePickerState(
            initialSelectedDateMillis = initialUtc,
            selectableDates =
                object : SelectableDates {
                    override fun isSelectableDate(utcTimeMillis: Long) =
                        !Instant
                            .ofEpochMilli(utcTimeMillis)
                            .atZone(ZoneOffset.UTC)
                            .toLocalDate()
                            .isAfter(today)

                    override fun isSelectableYear(year: Int) = year <= today.year
                },
        )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            DialogButton("OK") {
                picker.selectedDateMillis?.let {
                    val day = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()
                    onPicked(day.atStartOfDay(zone).toInstant().toEpochMilli())
                } ?: onDismiss()
            }
        },
        dismissButton = { DialogButton("Cancel", onClick = onDismiss) },
    ) { DatePicker(picker) }
}

@Composable
fun SettingsScreen(
    model: HomeViewModel,
    onBack: () -> Unit,
    onDisconnected: () -> Unit,
) {
    val state by model.state.collectAsState()
    val context = LocalContext.current
    SettingsContent(
        state,
        onBack,
        onPaused = { if (it) model.pause() else model.resume() },
        onMobileData = model::setUseMobileData,
        onCharging = model::setOnlyWhileCharging,
        onDisconnect = { model.disconnect(onDisconnected) },
        onWebApp = { state.connection?.let { openWebApp(context, it.server) } },
        version = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "",
    )
}

@Composable
fun SettingsContent(
    state: HomeState,
    onBack: () -> Unit,
    onPaused: (Boolean) -> Unit,
    onMobileData: (Boolean) -> Unit,
    onCharging: (Boolean) -> Unit,
    onDisconnect: () -> Unit,
    version: String,
    onWebApp: () -> Unit = {},
) {
    var confirm by rememberSaveable { mutableStateOf(false) }
    var licences by rememberSaveable { mutableStateOf(false) }
    Page("Settings", onBack = onBack) {
        Rows(
            { SwitchRow("Pause backups", "Stops all uploads", state.paused, onPaused) },
            { SwitchRow("Use mobile data", "Otherwise only on Wi-Fi", state.useMobileData, onMobileData) },
            {
                SwitchRow(
                    "Only while charging",
                    "Saves battery",
                    state.onlyWhileCharging,
                    onCharging,
                )
            },
        )
        state.connection?.let { ServerCard(it, onWebApp) }
        Column {
            LinkButton("Disconnect this phone", color = MaterialTheme.colorScheme.error) { confirm = true }
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Muted("Lightcella $version")
                DialogButton("Licences", color = MaterialTheme.colorScheme.onSurfaceVariant) { licences = true }
            }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Disconnect this phone?") },
            text = {
                Text(
                    "Backups stop and this phone forgets its folder choices. Nothing is deleted on the server. " +
                        "Delete this phone's device password in the web app too.",
                )
            },
            confirmButton = {
                DialogButton("Disconnect", color = MaterialTheme.colorScheme.error) {
                    confirm = false
                    onDisconnect()
                }
            },
            dismissButton = { DialogButton("Cancel") { confirm = false } },
        )
    }
    if (licences) {
        AlertDialog(
            onDismissRequest = { licences = false },
            title = { Text("Licences") },
            text = {
                Text(
                    "Inter, by Rasmus Andersson: SIL Open Font License 1.1.\n\n" +
                        "AndroidX, CameraX, Jetpack Compose, OkHttp, Kotlin and ZXing: Apache License 2.0.",
                )
            },
            confirmButton = { DialogButton("OK") { licences = false } },
        )
    }
}

/** The server, as the app reaches it, and this phone's name and expiry there. */
@Composable
private fun ServerCard(
    connection: Connection,
    onWebApp: () -> Unit,
) {
    val url = connection.server.toHttpUrlOrNull()
    val address =
        when {
            url == null -> connection.server
            url.isHttps && url.port == 443 -> url.host
            else -> url.toString().removeSuffix("/")
        }
    val expiry = connection.expiresAt?.let { "connected until " + Words.day(it * 1000) } ?: "connected, no end date"
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionLabel("Server")
        Column(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(address, style = MaterialTheme.typography.titleMedium)
            Muted(listOf(connection.name, expiry).filter { it.isNotEmpty() }.joinToString(" · "))
            if (url != null && !url.isHttps) {
                Text(
                    "Not encrypted",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        SecondaryButton("Open web app", onWebApp)
    }
}

@Composable
fun NotBackedUpScreen(
    model: HomeViewModel,
    onBack: () -> Unit,
) {
    val state by model.state.collectAsState()
    NotBackedUpContent(state, onBack, onTryAgain = model::backUpNow)
}

@Composable
fun NotBackedUpContent(
    state: HomeState,
    onBack: () -> Unit,
    onTryAgain: () -> Unit,
) {
    val busy = state.running || state.starting
    Page(
        "Not backed up",
        onBack = onBack,
        bottom = { if (state.notBackedUp.isNotEmpty()) PrimaryButton("Try again", onTryAgain, busy = busy) },
    ) {
        if (state.notBackedUp.isEmpty()) {
            EmptyLine("Everything is backed up.")
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Muted("These files were not backed up.", Modifier.weight(1f))
                InfoTip("Try again sends them again, and asks the server whether the deleted ones may come back.")
            }
            Rows(
                *state.notBackedUp
                    .map<BackupRecord, @Composable () -> Unit> { record ->
                        {
                            ListRow(
                                record.media.name,
                                reason(record) + (record.media.folderName?.let { " · $it" } ?: ""),
                            )
                        }
                    }.toTypedArray(),
            )
            val more =
                (state.counts[BackupState.FAILED] ?: 0) + (state.counts[BackupState.BLOCKED] ?: 0) - NOT_BACKED_UP_SHOWN
            if (state.notBackedUp.size >= NOT_BACKED_UP_SHOWN && more > 0) Muted("And ${Words.count(more)} more.")
        }
    }
}

/** The app's own words: what the server said is not shown. */
private fun reason(record: BackupRecord): String =
    when {
        record.state == BackupState.BLOCKED -> "Deleted in the web app"
        record.error == "The server does not take this file type" -> "The server does not take this type"
        record.error == "Larger than the server accepts" -> "Larger than the server accepts"
        record.error == "Empty file" -> "Empty file"
        record.error?.startsWith("The server computed another hash") == true -> "Arrived damaged twice"
        record.state == BackupState.FAILED -> "Failed 5 times · retries in a week"
        else -> "Not sent yet · retries next backup"
    }
