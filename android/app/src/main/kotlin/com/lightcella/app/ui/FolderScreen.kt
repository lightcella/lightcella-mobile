package com.lightcella.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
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
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toIntRect
import coil3.compose.AsyncImage
import com.lightcella.app.Folder
import com.lightcella.app.FolderItem
import com.lightcella.core.BackupState
import com.lightcella.core.FolderRule
import com.lightcella.core.Pick
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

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

/** A folder's items with its months, newest first, and the line of a Since rule before the first it leaves out. */
fun gridEntries(
    items: List<FolderItem>,
    rule: FolderRule,
): List<GridEntry> {
    val since = (rule as? FolderRule.Since)?.sinceMillis
    val entries = ArrayList<GridEntry>(items.size + 48)
    var month: String? = null
    var limitShown = false
    for (item in items) {
        if (since != null && !limitShown && item.takenMillis < since) {
            entries += GridEntry.Limit(since)
            limitShown = true
            month = null
        }
        val label = Words.month(item.takenMillis)
        if (label != month) {
            entries += GridEntry.Month(label, "month ${entries.size}")
            month = label
        }
        entries += GridEntry.Item(item)
    }
    return entries
}

@Composable
fun FolderScreen(
    model: HomeViewModel,
    folderId: Long,
    onBack: () -> Unit,
) {
    val state by model.state.collectAsState()
    val view by model.folder.collectAsState()
    LaunchedEffect(folderId) { model.openFolder(folderId) }
    FolderContent(
        state = state,
        folderId = folderId,
        entries = view?.takeIf { it.folderId == folderId }?.entries,
        onBack = onBack,
        onRule = model::setRule,
        onPick = { ids, pick -> model.setPick(ids, pick) },
    )
}

/** A folder's items, by month, each with its state; its rule on top; picked by hand with a long press. */
@Composable
fun FolderContent(
    state: HomeState,
    folderId: Long,
    /** Null while they load. */
    entries: List<GridEntry>?,
    onBack: () -> Unit,
    onRule: (Long, FolderRule) -> Unit,
    onPick: (Set<Long>, Pick?) -> Unit,
    /** For screenshots. */
    initiallySelected: Set<Long> = emptySet(),
) {
    val folder = state.folders.firstOrNull { it.id == folderId }
    val rule = state.rules[folderId] ?: state.defaultRule
    val selected = rememberSaveable { mutableStateOf(initiallySelected) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = selected.value.isNotEmpty()) { selected.value = emptySet() }
    val pickedSelected =
        remember(entries, selected.value) {
            entries.orEmpty().any { it is GridEntry.Item && it.item.id in selected.value && it.item.pick != null }
        }
    Page(
        folder?.name?.ifEmpty { "Other" } ?: "",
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
                        canUndo = pickedSelected,
                        onPick = { pick ->
                            onPick(selected.value, pick)
                            selected.value = emptySet()
                        },
                    )
                }
            },
    ) {
        // In the grid, so that at large font sizes it scrolls away and leaves the photos the room.
        val header =
            @Composable {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    RuleBox(rule) { choosing = true }
                    if (folder != null) Muted(folderCount(folder, rule, entries))
                }
            }
        when {
            entries == null -> {
                header()
            }

            entries.isEmpty() -> {
                header()
                EmptyLine("No photos here any more.")
            }

            else -> {
                PhotoGrid(entries, selected, header)
            }
        }
    }
    if (choosing && folder != null) {
        RuleSheet(
            title = folder.name.ifEmpty { "Other" },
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

/** "3 picked · 30 of 32 backed up", or how many there are in a folder that is off. */
private fun folderCount(
    folder: Folder,
    rule: FolderRule,
    entries: List<GridEntry>?,
): String {
    val items = entries.orEmpty().mapNotNull { (it as? GridEntry.Item)?.item }
    val waiting = items.count { it.state == BackupState.PENDING }
    val failed = items.count { it.state == BackupState.FAILED }
    val picked = items.count { it.pick != null }
    // A number keeps to its word when the line wraps.
    return listOfNotNull(
        countLine(folder, rule),
        if (waiting > 0) "${Words.count(waiting)}\u00A0waiting" else null,
        if (failed > 0) "${Words.count(failed)}\u00A0not backed up" else null,
        // Elsewhere the marks on the photos show them; in a folder that is off they are all that goes.
        if (picked > 0 && rule == FolderRule.Off) "${Words.count(picked)}\u00A0picked" else null,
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
            .clickable(onClickLabel = "Change", role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(ruleName(rule), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text("Change", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Icon(
            Glyphs.Down,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp).size(18.dp),
        )
    }
}

@Composable
private fun ColumnScope.PhotoGrid(
    entries: List<GridEntry>,
    selected: MutableState<Set<Long>>,
    header: @Composable () -> Unit,
) {
    val grid = rememberLazyGridState()
    val scrollSpeed = remember { mutableFloatStateOf(0f) }
    // While a drag-select is held at the top or bottom edge, the grid scrolls on its own.
    LaunchedEffect(scrollSpeed.floatValue) {
        if (scrollSpeed.floatValue != 0f) {
            while (isActive) {
                grid.scrollBy(scrollSpeed.floatValue)
                delay(10)
            }
        }
    }
    val index = remember(entries) { entries.indices.filter { entries[it] is GridEntry.Item } }
    val selecting = selected.value.isNotEmpty()
    val haptics = LocalHapticFeedback.current
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 80.dp),
        state = grid,
        modifier =
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .dragToSelect(grid, entries, index, selected, scrollSpeed, haptics),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        item(key = "header", span = { GridItemSpan(maxLineSpan) }, contentType = "header") { header() }
        items(
            count = entries.size,
            key = { entries[it].key },
            span = { if (entries[it] is GridEntry.Item) GridItemSpan(1) else GridItemSpan(maxLineSpan) },
            contentType = { entries[it]::class },
        ) { i ->
            when (val entry = entries[i]) {
                is GridEntry.Month -> {
                    MonthLabel(entry.label)
                }

                is GridEntry.Limit -> {
                    LimitLine(entry.sinceMillis)
                }

                is GridEntry.Item -> {
                    val id = entry.item.id
                    Cell(entry.item, selecting, id in selected.value) { on ->
                        selected.value = if (on) selected.value + id else selected.value - id
                    }
                }
            }
        }
    }
}

/**
 * A long press selects the item under it, and dragging on selects every item from there to the finger, as in a
 * gallery. Taps are the items' own. From Android's photo grid sample.
 */
private fun Modifier.dragToSelect(
    grid: LazyGridState,
    entries: List<GridEntry>,
    /** The positions in [entries] of the items, in order. */
    index: List<Int>,
    selected: MutableState<Set<Long>>,
    scrollSpeed: MutableState<Float>,
    haptics: HapticFeedback,
): Modifier =
    pointerInput(entries) {
        fun itemAt(point: Offset): Int? =
            grid.layoutInfo.visibleItemsInfo
                .find { it.size.toIntRect().contains(point.round() - it.offset) }
                ?.index
                ?.takeIf { entries[it] is GridEntry.Item }

        fun idsBetween(
            a: Int,
            b: Int,
        ): Set<Long> {
            val from = index.binarySearch(minOf(a, b))
            val to = index.binarySearch(maxOf(a, b))
            return (from..to).mapTo(HashSet()) { (entries[index[it]] as GridEntry.Item).item.id }
        }
        var start: Int? = null
        var current: Int? = null
        var before = emptySet<Long>()
        val edge = 48.dp.toPx()
        detectDragGesturesAfterLongPress(
            onDragStart = { point ->
                itemAt(point)?.let {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    start = it
                    current = it
                    before = selected.value
                    selected.value = before + idsBetween(it, it)
                }
            },
            onDragCancel = {
                start = null
                scrollSpeed.value = 0f
            },
            onDragEnd = {
                start = null
                scrollSpeed.value = 0f
            },
            onDrag = { change, _ ->
                val from = start ?: return@detectDragGesturesAfterLongPress
                val y = change.position.y
                scrollSpeed.value =
                    when {
                        y > size.height - edge -> (y - (size.height - edge)) / 4
                        y < edge -> -(edge - y) / 4
                        else -> 0f
                    }
                itemAt(change.position)?.let {
                    if (it != current) {
                        current = it
                        selected.value = before + idsBetween(from, it)
                    }
                }
            },
        )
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
            "Before ${Words.day(sinceMillis)} · left out",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outline)
    }
}

/** What TalkBack says of an item's state, and the mark it has. */
private fun stateWords(item: FolderItem): String =
    when (item.state) {
        BackupState.UPLOADED -> "backed up"
        BackupState.PENDING -> "waiting"
        BackupState.FAILED -> "not backed up"
        BackupState.BLOCKED -> "deleted on the server"
        BackupState.EXCLUDED -> "left out"
    }

@Composable
private fun Cell(
    item: FolderItem,
    selecting: Boolean,
    selected: Boolean,
    onSelected: (Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val out = item.state == BackupState.EXCLUDED || item.state == BackupState.BLOCKED
    val pick =
        when (item.pick) {
            Pick.ALWAYS -> "Always"
            Pick.NEVER -> "Never"
            null -> null
        }
    val description =
        listOfNotNull(
            if (item.thumbnail.video) "Video" else "Photo",
            Words.day(item.takenMillis),
            stateWords(item),
            when (item.pick) {
                Pick.ALWAYS -> "set to always back up"
                Pick.NEVER -> "set to never back up"
                null -> null
            },
        ).joinToString(", ")
    Box(
        Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(4.dp))
            .background(colors.surfaceContainerHigh)
            .toggleable(value = selected, role = Role.Checkbox, onValueChange = onSelected)
            .semantics { contentDescription = description },
    ) {
        AsyncImage(
            model = item.thumbnail,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alpha = if (out) 0.35f else 1f,
            modifier = Modifier.fillMaxSize().then(if (out) Modifier.hatched(colors.background) else Modifier),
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

/** The state of an item in a small disc: backed up, waiting, or not backed up. None for what is left out. */
@Composable
private fun Mark(
    state: BackupState,
    modifier: Modifier,
) {
    val (glyph: ImageVector, tint: Color) =
        when (state) {
            BackupState.UPLOADED -> Glyphs.Check to Success
            BackupState.PENDING -> Glyphs.Dot to Color.White
            BackupState.FAILED -> Glyphs.Bang to MaterialTheme.colorScheme.error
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
            "${Words.count(count)} selected",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f),
        )
        InfoTip(
            "Back up these: sent even when the folder leaves them out. Never back up: not sent from now on; " +
                "what is already backed up stays on the server. Follow folder: back to the folder's choice.",
        )
    }
    // Side by side; one above the other at large font sizes, where their words would wrap.
    if (LocalDensity.current.fontScale > 1.3f) {
        PrimaryButton("Back up these", { onPick(Pick.ALWAYS) })
        SecondaryButton("Never back up") { onPick(Pick.NEVER) }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.weight(1f)) { PrimaryButton("Back up these", { onPick(Pick.ALWAYS) }) }
            Box(Modifier.weight(1f)) { SecondaryButton("Never back up") { onPick(Pick.NEVER) } }
        }
    }
    if (canUndo) LinkButton("Follow folder") { onPick(null) }
}
