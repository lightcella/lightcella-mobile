package com.lightcella.app.ui.folders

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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.lightcella.app.AppState
import com.lightcella.app.R
import com.lightcella.app.data.Folder
import com.lightcella.app.ui.common.Chevron
import com.lightcella.app.ui.common.DialogButton
import com.lightcella.app.ui.common.EmptyLine
import com.lightcella.app.ui.common.Glyphs
import com.lightcella.app.ui.common.InfoTip
import com.lightcella.app.ui.common.ListRow
import com.lightcella.app.ui.common.Muted
import com.lightcella.app.ui.common.Page
import com.lightcella.app.ui.common.Rows
import com.lightcella.app.ui.common.Words
import com.lightcella.core.FolderRule
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** Past this many folders, a search field helps find one. */
internal const val SEARCH_FROM = 12

@Composable
fun FoldersScreen(
    model: FoldersViewModel,
    onBack: () -> Unit,
    onOpen: (Long) -> Unit,
) {
    val state by model.state.collectAsStateWithLifecycle()
    FoldersContent(
        state,
        onBack,
        onRefresh = model::refresh,
        onOpen = onOpen,
        onDefaultRule = model::setDefaultRule,
    )
}

/** Each folder of the phone with its latest photo and its rule; a tap opens the folder. */
@Composable
fun FoldersContent(
    state: AppState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onOpen: (Long) -> Unit,
    onDefaultRule: (FolderRule) -> Unit,
    modifier: Modifier = Modifier,
    /** For screenshots: the choices for folders made later are open. */
    initiallyOpen: Boolean = false,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var open by rememberSaveable { mutableStateOf(initiallyOpen) }
    val ruleOf = { folder: Folder -> state.rules[folder.id] ?: state.defaultRule }
    // Folders that are backed up first, then by name, so two of one name sit together.
    val folders =
        state.folders
            .matching(query)
            .sortedWith(
                compareByDescending<Folder> { ruleOf(it) != FolderRule.Off }
                    .thenBy(String.CASE_INSENSITIVE_ORDER, Folder::name)
                    .thenBy { it.removable },
            )
    Page(
        stringResource(R.string.common_folders),
        modifier = modifier,
        onBack = onBack,
        refreshing = state.refreshing,
        onRefresh = onRefresh,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Muted(stringResource(R.string.folders_intro), Modifier.weight(1f))
            InfoTip(stringResource(R.string.folders_intro_details))
        }
        if (state.folders.size > SEARCH_FROM) {
            FolderSearch(query) { query = it }
        }
        if (state.folders.isEmpty()) {
            EmptyLine(stringResource(R.string.folders_none))
        } else if (folders.isEmpty()) {
            EmptyLine(stringResource(R.string.folders_no_match))
        }
        Rows(
            *folders
                .map<Folder, @Composable () -> Unit> { folder ->
                    {
                        val rule = ruleOf(folder)
                        ListRow(
                            folder.name.ifEmpty { stringResource(R.string.common_other_folder) },
                            // The choice first, on the line: beside the name it squeezes it at large font sizes.
                            line = ruleName(rule) + " · " + folderLine(folder, rule, state.folders),
                            onClick = { onOpen(folder.id) },
                            clickLabel = stringResource(R.string.folders_open),
                            start = { Cover(folder) },
                        ) { Chevron() }
                    }
                }.toTypedArray(),
            {
                ListRow(
                    stringResource(R.string.folders_new),
                    line = stringResource(R.string.folders_new_line, ruleName(state.defaultRule)),
                    onClick = { open = true },
                    clickLabel = stringResource(R.string.common_change),
                    start = { Cover(null) },
                ) { Chevron() }
            },
        )
    }
    if (open) {
        RuleSheet(
            title = stringResource(R.string.folders_new),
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

/** The field that narrows a long list of folders. */
@Composable
internal fun FolderSearch(
    query: String,
    onQuery: (String) -> Unit,
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQuery,
        placeholder = { Text(stringResource(R.string.folders_find)) },
        leadingIcon = { Icon(Glyphs.Search, contentDescription = null, modifier = Modifier.size(20.dp)) },
        singleLine = true,
        shape = RoundedCornerShape(28.dp),
        modifier = Modifier.fillMaxWidth(),
    )
}

/** The folders whose name or place has [query] in it; all of them for a blank one. */
internal fun List<Folder>.matching(query: String): List<Folder> {
    if (query.isBlank()) return this
    return filter { it.name.contains(query, ignoreCase = true) || it.path.contains(query, ignoreCase = true) }
}

/** A folder's latest photo, so two folders of one name look different; a blank square for New folders. */
@Composable
internal fun Cover(folder: Folder?) {
    val shape = RoundedCornerShape(8.dp)
    AsyncImage(
        model = folder?.cover,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier.size(48.dp).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHigh, shape),
    )
}

/**
 * "1,204 of 1,210 backed up", or "812 photos and videos" for a folder left out, after [folderPlace] when there is one.
 */
@Composable
private fun folderLine(
    folder: Folder,
    rule: FolderRule,
    all: List<Folder>,
): String {
    // Without "backed up": in the list the line would wrap for it.
    return listOfNotNull(folderPlace(folder, all), countLine(folder, rule, short = true)).joinToString(" · ")
}

/** Where the folder is, only when another one has its name: "SD card", "Phone", or its path when both are on the phone. */
@Composable
internal fun folderPlace(
    folder: Folder,
    all: List<Folder>,
): String? {
    val twins = all.filter { it.name == folder.name && it.id != folder.id }
    return when {
        twins.isEmpty() -> null
        twins.any { it.removable == folder.removable } -> folder.path.ifEmpty { null }
        folder.removable -> stringResource(R.string.folders_sd_card)
        else -> stringResource(R.string.folders_phone)
    }
}

/** "1,204 of 1,210 backed up" ([short]: without "backed up"), or "812 photos and videos" for a folder that is off. */
@Composable
internal fun countLine(
    folder: Folder,
    rule: FolderRule,
    short: Boolean = false,
): String =
    when {
        rule == FolderRule.Off -> {
            pluralStringResource(R.plurals.folders_items, folder.items, Words.count(folder.items))
        }

        else -> {
            stringResource(
                if (short) R.string.folders_count_of else R.string.folders_count_of_backed_up,
                Words.count(folder.backedUp),
                Words.count(folder.included),
            )
        }
    }

@Composable
fun ruleName(rule: FolderRule) =
    when (rule) {
        FolderRule.Off -> stringResource(R.string.rule_off)
        is FolderRule.FromNow -> stringResource(R.string.rule_from_now)
        is FolderRule.Since -> stringResource(R.string.rule_since, Words.day(rule.sinceMillis))
        FolderRule.Everything -> stringResource(R.string.rule_everything)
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
                stringResource(R.string.rule_off),
                if (folder != null) stringResource(R.string.rule_off_folder) else stringResource(R.string.rule_off_new),
                current == FolderRule.Off,
            ) { onRule(FolderRule.Off) }
            // For folders made later, every photo is new: From now on would be Everything.
            if (folder != null) {
                Choice(
                    stringResource(R.string.rule_from_now),
                    stringResource(R.string.rule_from_now_line, Words.count(items ?: 0)),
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
                if (current is FolderRule.Since) {
                    stringResource(R.string.rule_since, Words.day(current.sinceMillis))
                } else {
                    stringResource(R.string.rule_since_pick)
                },
                stringResource(R.string.rule_since_line),
                current is FolderRule.Since,
            ) { picking = true }
            Choice(
                stringResource(R.string.rule_everything),
                if (items != null) {
                    stringResource(R.string.rule_everything_count, Words.count(items))
                } else {
                    stringResource(R.string.rule_everything_new)
                },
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
            DialogButton(stringResource(R.string.common_ok)) {
                picker.selectedDateMillis?.let {
                    val day = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()
                    onPicked(day.atStartOfDay(zone).toInstant().toEpochMilli())
                } ?: onDismiss()
            }
        },
        dismissButton = { DialogButton(stringResource(R.string.common_cancel), onClick = onDismiss) },
    ) { DatePicker(picker) }
}
