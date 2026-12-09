package com.lightcella.app.ui.folders

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemContentType
import androidx.paging.compose.itemKey
import coil3.compose.AsyncImage
import com.lightcella.app.AppState
import com.lightcella.app.R
import com.lightcella.app.data.Folder
import com.lightcella.app.data.FolderCounts
import com.lightcella.app.data.FolderItem
import com.lightcella.app.ui.common.DialogButton
import com.lightcella.app.ui.common.EmptyLine
import com.lightcella.app.ui.common.Glyphs
import com.lightcella.app.ui.common.InfoTip
import com.lightcella.app.ui.common.LinkButton
import com.lightcella.app.ui.common.Muted
import com.lightcella.app.ui.common.Page
import com.lightcella.app.ui.common.PrimaryButton
import com.lightcella.app.ui.common.SecondaryButton
import com.lightcella.app.ui.common.Success
import com.lightcella.app.ui.common.Words
import com.lightcella.core.BackupState
import com.lightcella.core.FolderRule
import com.lightcella.core.Pick
import kotlinx.coroutines.flow.collectLatest

/** A row of a folder's grid: a month, the line of a date limit, or an item. */
sealed interface GridEntry {
    val key: Any

    class Month(
        val label: String,
        override val key: Any,
    ) : GridEntry

    class Limit(
        val sinceMillis: Long,
    ) : GridEntry {
        override val key: Any get() = "limit"
    }

    class Item(
        val item: FolderItem,
    ) : GridEntry {
        override val key: Any get() = item.id
    }
}

@Composable
fun FolderScreen(
    model: FolderViewModel,
    onBack: () -> Unit,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val entries = model.entries.collectAsLazyPagingItems()
    val counts by model.counts.collectAsStateWithLifecycle()
    val picked by model.picked.collectAsStateWithLifecycle()
    val asking by model.asking.collectAsStateWithLifecycle()
    // Its last photo deleted, the folder leaves the list: back to the list, not an empty page with nothing to change.
    val gone = state.folders.isNotEmpty() && state.folders.none { it.id == model.folderId }
    LaunchedEffect(gone) { if (gone) onBack() }
    FolderContent(
        state = state,
        folderId = model.folderId,
        entries = entries,
        counts = counts,
        canUndo = picked,
        asking = asking,
        onBack = onBack,
        onRule = { _, rule -> model.setRule(rule) },
        onPick = model::pick,
        onAnswer = model::answer,
        between = model::between,
        selected = model.selection,
    )
}

/** A folder's items, by month, each with its state; its rule on top; picked by hand with a long press. */
@Suppress("ComposeMutableParameters")
// The selection is a MutableState, which Compose observes, rather than a value and a callback: the caller keeps it
// past a rotation, and the drag-select writes it as the finger moves.
@Composable
fun FolderContent(
    state: AppState,
    folderId: Long,
    entries: LazyPagingItems<GridEntry>,
    /** Null while they are counted. */
    counts: FolderCounts?,
    /** Whether one of the items selected is picked by hand, so that the selection can undo it. */
    canUndo: Boolean,
    /** The question about items deleted in the web app, while it is open. */
    asking: DeletedQuestion?,
    onBack: () -> Unit,
    onRule: (Long, FolderRule) -> Unit,
    onPick: (Pick?) -> Unit,
    /** True to back up the deleted items anyway; false to leave it all as it was. */
    onAnswer: (Boolean) -> Unit,
    /** The items from one to another, in the order of the grid. */
    between: suspend (Long, Long) -> Set<Long>,
    modifier: Modifier = Modifier,
    /** Kept by the caller, so that it outlives a rotation however large it is. */
    selected: MutableState<Set<Long>> = remember { mutableStateOf(emptySet()) },
) {
    val folder = state.folders.firstOrNull { it.id == folderId }
    val rule = state.rules[folderId] ?: state.defaultRule
    var choosing by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = selected.value.isNotEmpty()) { selected.value = emptySet() }
    Page(
        folder?.name?.ifEmpty { stringResource(R.string.common_other_folder) } ?: "",
        modifier = modifier,
        // As system Back: a selection is cleared before the screen is left.
        onBack = { if (selected.value.isEmpty()) onBack() else selected.value = emptySet() },
        subtitle = folder?.path?.ifEmpty { null },
        scroll = false,
        bottom =
            if (selected.value.isEmpty()) {
                null
            } else {
                {
                    SelectionBar(
                        count = selected.value.size,
                        canUndo = canUndo,
                        onPick = onPick,
                    )
                }
            },
    ) {
        // In the grid, so that at large font sizes it scrolls away and leaves the photos the room.
        val header =
            @Composable {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    RuleBox(rule) { choosing = true }
                    if (folder != null) Muted(folderCount(folder, rule, counts))
                }
            }
        when {
            entries.itemCount == 0 && entries.loadState.refresh is LoadState.Loading -> {
                header()
            }

            entries.itemCount == 0 && entries.loadState.refresh is LoadState.Error -> {
                header()
                EmptyLine(stringResource(R.string.folder_not_read))
            }

            entries.itemCount == 0 -> {
                header()
                EmptyLine(stringResource(R.string.folder_empty))
            }

            else -> {
                PhotoGrid(entries, selected, between, header)
            }
        }
    }
    asking?.let { question ->
        val count = question.selected.size
        val deleted = question.deleted.size
        // "This was" or "these were" only when all of the selection was deleted; else how many of it.
        val text =
            when {
                deleted == 1 && count == 1 -> stringResource(R.string.folder_deleted_this)
                deleted == count -> stringResource(R.string.folder_deleted_these)
                deleted == 1 -> stringResource(R.string.folder_deleted_one_of)
                else -> stringResource(R.string.folder_deleted_some_of, Words.count(deleted))
            }
        AlertDialog(
            onDismissRequest = { onAnswer(false) },
            text = { Text(text) },
            confirmButton = { DialogButton(stringResource(R.string.folder_back_up_anyway)) { onAnswer(true) } },
            dismissButton = { DialogButton(stringResource(R.string.common_cancel)) { onAnswer(false) } },
        )
    }
    if (choosing && folder != null) {
        RuleSheet(
            title = folder.name.ifEmpty { stringResource(R.string.common_other_folder) },
            folder = folder,
            current = rule,
            onDismiss = { choosing = false },
            onRule = {
                choosing = false
                onRule(folderId, it)
            },
        )
    }
}

/** "30 of 32 backed up · 2 waiting", or how many there are in a folder that is off and how many are picked. */
@Composable
private fun folderCount(
    folder: Folder,
    rule: FolderRule,
    counts: FolderCounts?,
): String {
    val waiting = counts?.waiting ?: 0
    val failed = counts?.failed ?: 0
    val picked = counts?.picked ?: 0
    // A number keeps to its word when the line wraps.
    return listOfNotNull(
        countLine(folder, rule),
        if (waiting > 0) stringResource(R.string.folder_waiting, Words.count(waiting)) else null,
        if (failed > 0) stringResource(R.string.folder_not_backed_up, Words.count(failed)) else null,
        // Elsewhere the marks on the photos show them; in a folder that is off they are all that goes.
        if (picked > 0 && rule == FolderRule.Off) stringResource(R.string.folder_picked, Words.count(picked)) else null,
    ).joinToString(" · ")
}

@Composable
private fun RuleBox(
    rule: FolderRule,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(shape)
            .border(1.dp, MaterialTheme.colorScheme.outline, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(ruleName(rule), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(
            stringResource(R.string.common_change),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Icon(
            Glyphs.Down,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp).size(18.dp),
        )
    }
}

// The selection that FolderContent is given, shared with the drag-select.
@Suppress("ComposeMutableParameters")
@Composable
private fun ColumnScope.PhotoGrid(
    entries: LazyPagingItems<GridEntry>,
    selected: MutableState<Set<Long>>,
    between: suspend (Long, Long) -> Set<Long>,
    header: @Composable () -> Unit,
) {
    val grid = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val drag = remember { DragSelect(grid, selected, between, scope) }
    // While a drag-select is held at the top or bottom edge, the grid scrolls on its own, a step a frame, and the
    // selection follows what passes under the finger.
    LaunchedEffect(drag) {
        snapshotFlow { drag.speed != 0f }.collectLatest { moving ->
            while (moving) {
                withFrameNanos { }
                grid.scrollBy(drag.speed)
                drag.extend()
            }
        }
    }
    val selecting = selected.value.isNotEmpty()
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 80.dp),
        state = grid,
        modifier =
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .pointerInput(drag) { drag.detect(this) },
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        item(key = "header", span = { GridItemSpan(maxLineSpan) }, contentType = "header") { header() }
        items(
            count = entries.itemCount,
            key = entries.itemKey { it.key },
            // peek, not get: laying a row out does not ask for its page; showing it does. Items not loaded yet are
            // one cell wide, as most are.
            span = { i ->
                if (entries
                        .peek(
                            i,
                        ).let { it == null || it is GridEntry.Item }
                ) {
                    GridItemSpan(1)
                } else {
                    GridItemSpan(maxLineSpan)
                }
            },
            contentType = entries.itemContentType { it::class },
        ) { i ->
            when (val entry = entries[i]) {
                null -> {
                    Box(
                        Modifier
                            .aspectRatio(
                                1f,
                            ).clip(RoundedCornerShape(4.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    )
                }

                is GridEntry.Month -> {
                    MonthLabel(entry.label)
                }

                is GridEntry.Limit -> {
                    LimitLine(entry.sinceMillis)
                }

                is GridEntry.Item -> {
                    val id = entry.item.id
                    val on = id in selected.value
                    Cell(
                        entry.item,
                        selecting,
                        on,
                        onClick = { selected.value = if (on) selected.value - id else selected.value + id },
                        // Dragging on from here is the grid's; this is the press alone, and TalkBack's action.
                        onLongClick = { if (!on) selected.value += id },
                    )
                }
            }
        }
    }
}

@Composable
private fun MonthLabel(label: String) {
    Text(
        label,
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(top = 12.dp, bottom = 6.dp).semantics { heading() },
    )
}

@Composable
private fun LimitLine(sinceMillis: Long) {
    Row(
        Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outline)
        Text(
            stringResource(R.string.folder_before, Words.day(sinceMillis)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outline)
    }
}

/** What TalkBack says of an item's state, and the mark it has. */
@Composable
private fun stateWords(item: FolderItem): String =
    stringResource(
        when (item.state) {
            BackupState.UPLOADED -> R.string.folder_state_backed_up
            BackupState.PENDING -> R.string.folder_state_waiting
            BackupState.FAILED -> R.string.folder_state_not_backed_up
            BackupState.BLOCKED -> R.string.folder_state_deleted
            BackupState.EXCLUDED -> R.string.folder_state_left_out
        },
    )

@Composable
private fun Cell(
    item: FolderItem,
    selecting: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val out = item.state == BackupState.EXCLUDED || item.state == BackupState.BLOCKED
    val pick =
        when (item.pick) {
            Pick.ALWAYS, Pick.ANYWAY -> stringResource(R.string.folder_pick_always)
            Pick.NEVER -> stringResource(R.string.folder_pick_never)
            null -> null
        }
    val description =
        listOfNotNull(
            if (item.thumbnail.video) stringResource(R.string.folder_video) else stringResource(R.string.folder_photo),
            Words.day(item.takenMillis),
            stateWords(item),
            when (item.pick) {
                Pick.ALWAYS, Pick.ANYWAY -> stringResource(R.string.folder_pick_always_said)
                Pick.NEVER -> stringResource(R.string.folder_pick_never_said)
                null -> null
            },
        ).joinToString(", ")
    Box(
        Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(4.dp))
            .background(colors.surfaceContainerHigh)
            // A long press is not a tap: let go, it leaves the item it selected selected.
            .combinedClickable(
                onLongClickLabel = stringResource(R.string.folder_select),
                onLongClick = onLongClick,
                onClick = onClick,
            ).semantics {
                contentDescription = description
                role = Role.Checkbox
                toggleableState = ToggleableState(selected)
            },
    ) {
        AsyncImage(
            model = item.thumbnail,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alpha = if (out) 0.35f else 1f,
            modifier =
                Modifier.fillMaxSize().then(
                    if (item.state ==
                        BackupState.EXCLUDED
                    ) {
                        Modifier.hatched(colors.background)
                    } else {
                        Modifier
                    },
                ),
        )
        if (item.thumbnail.video) {
            Icon(
                Glyphs.Play,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.align(Alignment.BottomStart).padding(5.dp).size(16.dp),
            )
        }
        Mark(item.state, Modifier.align(Alignment.BottomEnd).padding(5.dp))
        if (selected) Box(Modifier.fillMaxSize().border(3.dp, colors.primary, RoundedCornerShape(4.dp)))
        // The label and the selection mark share the top: the label gives way rather than run under the mark.
        Row(
            Modifier.fillMaxWidth().padding(4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            if (pick != null) {
                // On a photo a few lines of text across fit at most: the label grows with the font size only so far.
                val scale = LocalDensity.current.fontScale
                Text(
                    pick,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp * (minOf(scale, 1.3f) / scale)),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier
                            .weight(1f, fill = false)
                            .background(Scrim, RoundedCornerShape(4.dp))
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            if (selected) {
                Icon(
                    Glyphs.Check,
                    contentDescription = null,
                    tint = colors.onPrimary,
                    modifier =
                        Modifier
                            .padding(start = 4.dp)
                            .size(22.dp)
                            .background(colors.primary, CircleShape)
                            .padding(3.dp),
                )
            } else if (selecting) {
                // Picking: each item shows it can be picked, on light photos too.
                Box(
                    Modifier
                        .padding(start = 4.dp)
                        .size(22.dp)
                        .background(Scrim, CircleShape)
                        .border(2.dp, Color.White, CircleShape),
                )
            }
        }
    }
}

private val Scrim = Color(0xB3011216)

// The disc is dark in both themes: its marks take the dark theme's tints.
private val MarkError = Color(0xFFE0714F)
private val MarkMuted = Color(0xFFD6D0C7)

/** The state of an item in a small disc: backed up, waiting, or not backed up. None for what is left out. */
@Composable
private fun Mark(
    state: BackupState,
    modifier: Modifier = Modifier,
) {
    val (glyph: ImageVector, tint: Color) =
        when (state) {
            BackupState.UPLOADED -> Glyphs.Check to Success
            BackupState.PENDING -> Glyphs.Dot to Color.White
            BackupState.FAILED -> Glyphs.Bang to MarkError
            BackupState.BLOCKED -> Glyphs.Blocked to MarkMuted
            else -> return
        }
    Icon(
        glyph,
        contentDescription = null,
        tint = tint,
        modifier = modifier.size(20.dp).background(Scrim, CircleShape).padding(3.dp),
    )
}

/** Thin diagonal lines over what is left out, so it reads as such without colour. */
private fun Modifier.hatched(color: Color) =
    drawWithContent {
        drawContent()
        val step = 8.dp.toPx()
        var x = -size.height
        while (x < size.width) {
            drawLine(color.copy(alpha = 0.5f), Offset(x, size.height), Offset(x + size.height, 0f), 1.dp.toPx())
            x += step
        }
    }

@Composable
private fun SelectionBar(
    count: Int,
    canUndo: Boolean,
    onPick: (Pick?) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.folder_selected, Words.count(count)),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f),
        )
        InfoTip(stringResource(R.string.folder_selection_details))
    }
    // Side by side; one above the other at large font sizes, where their words would wrap.
    if (LocalDensity.current.fontScale > 1.3f) {
        PrimaryButton(stringResource(R.string.folder_back_up_these), { onPick(Pick.ALWAYS) })
        SecondaryButton(stringResource(R.string.folder_never_back_up), { onPick(Pick.NEVER) })
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier.weight(1f),
            ) { PrimaryButton(stringResource(R.string.folder_back_up_these), { onPick(Pick.ALWAYS) }) }
            Box(
                Modifier.weight(1f),
            ) { SecondaryButton(stringResource(R.string.folder_never_back_up), { onPick(Pick.NEVER) }) }
        }
    }
    if (canUndo) LinkButton(stringResource(R.string.folder_follow)) { onPick(null) }
}
