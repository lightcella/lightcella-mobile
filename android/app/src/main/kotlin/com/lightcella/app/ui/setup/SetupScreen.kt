package com.lightcella.app.ui.setup

import android.text.format.Formatter
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lightcella.app.AppState
import com.lightcella.app.R
import com.lightcella.app.data.Folder
import com.lightcella.app.ui.common.Chevron
import com.lightcella.app.ui.common.DialogButton
import com.lightcella.app.ui.common.EmptyLine
import com.lightcella.app.ui.common.InfoTip
import com.lightcella.app.ui.common.LinkButton
import com.lightcella.app.ui.common.ListRow
import com.lightcella.app.ui.common.Muted
import com.lightcella.app.ui.common.Page
import com.lightcella.app.ui.common.PrimaryButton
import com.lightcella.app.ui.common.Rows
import com.lightcella.app.ui.common.SwitchRow
import com.lightcella.app.ui.common.Words
import com.lightcella.app.ui.folders.Cover
import com.lightcella.app.ui.folders.FolderSearch
import com.lightcella.app.ui.folders.RuleSheet
import com.lightcella.app.ui.folders.SEARCH_FROM
import com.lightcella.app.ui.folders.folderPlace
import com.lightcella.app.ui.folders.matching
import com.lightcella.app.ui.folders.ruleName
import com.lightcella.core.FolderRule

/**
 * After connecting: while the phone's photos are listed, a progress bar; then the folders to choose, and the answer.
 * [onDone] once the user has started the backup or put it off.
 */
@Composable
fun SetupScreen(
    model: SetupViewModel,
    modifier: Modifier = Modifier,
    onDone: () -> Unit,
) {
    val order by model.order.collectAsStateWithLifecycle()
    val state by model.state.collectAsStateWithLifecycle()
    val busy by model.busy.collectAsStateWithLifecycle()
    val canReset by model.canReset.collectAsStateWithLifecycle(false)
    val ids = order
    if (ids == null) {
        Page(stringResource(R.string.setup_title), modifier = modifier) {
            Muted(stringResource(R.string.setup_text))
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    } else {
        FirstBackupContent(
            state,
            ids,
            busy,
            canReset,
            onRefresh = model::refresh,
            onRule = model::setRule,
            onMobileData = model::setUseMobileData,
            onReset = model::reset,
            onStart = { model.finish(start = true, onDone) },
            onNotNow = { model.finish(start = false, onDone) },
            modifier = modifier,
        )
    }
}

/** The folders with their choices, the network choice, and the answer. Folders keep the place [order] gives them. */
@Composable
fun FirstBackupContent(
    state: AppState,
    order: List<Long>,
    busy: Boolean,
    canReset: Boolean,
    onRefresh: () -> Unit,
    onRule: (Long?, FolderRule) -> Unit,
    onMobileData: (Boolean) -> Unit,
    onReset: () -> Unit,
    onStart: () -> Unit,
    onNotNow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // The folder whose choices are open; the New folders row has no folder.
    var editing by rememberSaveable { mutableStateOf<Long?>(null) }
    var editingNew by rememberSaveable { mutableStateOf(false) }
    var confirmReset by rememberSaveable { mutableStateOf(false) }
    val place = order.withIndex().associate { it.value to it.index }
    var query by rememberSaveable { mutableStateOf("") }
    val folders = state.folders.matching(query).sortedBy { place[it.id] ?: Int.MAX_VALUE }
    Page(
        stringResource(R.string.setup_ready_title),
        modifier = modifier,
        refreshing = state.refreshing,
        onRefresh = onRefresh,
        bottom = {
            Muted(totalLine(state), Modifier.fillMaxWidth())
            PrimaryButton(
                stringResource(R.string.setup_start),
                onStart,
                enabled = !state.nothingChosen,
                busy = busy,
            )
            LinkButton(stringResource(R.string.setup_not_now), onClick = { if (!busy) onNotNow() })
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Muted(stringResource(R.string.folders_intro), Modifier.weight(1f))
            InfoTip(stringResource(R.string.setup_ready_details))
        }
        if (state.folders.size > SEARCH_FROM) FolderSearch(query) { query = it }
        if (state.folders.isEmpty()) {
            EmptyLine(stringResource(R.string.folders_none))
        } else if (folders.isEmpty()) {
            EmptyLine(stringResource(R.string.folders_no_match))
        }
        Rows(
            *folders
                .map<Folder, @Composable () -> Unit> { folder ->
                    {
                        val rule = state.rules[folder.id] ?: state.defaultRule
                        ListRow(
                            folder.name.ifEmpty { stringResource(R.string.common_other_folder) },
                            line =
                                listOfNotNull(
                                    ruleName(rule),
                                    folderPlace(folder, state.folders),
                                    detail(folder, rule),
                                ).joinToString(" · "),
                            onClick = { editing = folder.id },
                            clickLabel = stringResource(R.string.common_change),
                            start = { Cover(folder) },
                        ) { Chevron() }
                    }
                }.toTypedArray(),
            {
                ListRow(
                    stringResource(R.string.folders_new),
                    line = stringResource(R.string.folders_new_line, ruleName(state.defaultRule)),
                    onClick = { editingNew = true },
                    clickLabel = stringResource(R.string.common_change),
                    start = { Cover(null) },
                ) { Chevron() }
            },
        )
        SwitchRow(
            stringResource(R.string.settings_mobile_data),
            stringResource(R.string.settings_mobile_data_line),
            state.useMobileData,
            onMobileData,
        )
        if (canReset) LinkButton(stringResource(R.string.setup_reset)) { confirmReset = true }
    }
    val open = folders.firstOrNull { it.id == editing }
    if (open != null) {
        RuleSheet(
            title = open.name.ifEmpty { stringResource(R.string.common_other_folder) },
            folder = open,
            current = state.rules[open.id] ?: state.defaultRule,
            onDismiss = { editing = null },
            onRule = {
                editing = null
                onRule(open.id, it)
            },
        )
    }
    if (editingNew) {
        RuleSheet(
            title = stringResource(R.string.folders_new),
            folder = null,
            current = state.defaultRule,
            onDismiss = { editingNew = false },
            onRule = {
                editingNew = false
                onRule(null, it)
            },
        )
    }
    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text(stringResource(R.string.setup_reset_title)) },
            text = { Text(stringResource(R.string.setup_reset_text)) },
            confirmButton = {
                DialogButton(stringResource(R.string.setup_reset_confirm)) {
                    confirmReset = false
                    onReset()
                }
            },
            dismissButton = { DialogButton(stringResource(R.string.common_cancel)) { confirmReset = false } },
        )
    }
}

/** What the rule will send, before anything has: "1,284 files · 14 GB", or "New photos only". */
@Composable
private fun detail(
    folder: Folder,
    rule: FolderRule,
): String {
    val context = LocalContext.current
    val items = pluralStringResource(R.plurals.home_files, folder.items, Words.count(folder.items))
    return when (rule) {
        FolderRule.Off, FolderRule.Everything -> {
            items + " · " + Formatter.formatShortFileSize(context, folder.bytes)
        }

        is FolderRule.FromNow -> {
            stringResource(R.string.setup_new_only)
        }

        is FolderRule.Since -> {
            stringResource(R.string.folders_count_of, Words.count(folder.included), Words.count(folder.items)) +
                " · " + Formatter.formatShortFileSize(context, folder.includedBytes)
        }
    }
}

/** All that the choices take in, so a large first upload is no surprise. */
@Composable
private fun totalLine(state: AppState): String {
    val included = state.folders.sumOf { it.included }
    return when {
        state.nothingChosen -> {
            stringResource(R.string.home_no_folder_chosen)
        }

        included == 0 -> {
            stringResource(R.string.setup_new_only)
        }

        else -> {
            pluralStringResource(R.plurals.folders_items, included, Words.count(included)) + " · " +
                Formatter.formatShortFileSize(LocalContext.current, state.folders.sumOf { it.includedBytes })
        }
    }
}
