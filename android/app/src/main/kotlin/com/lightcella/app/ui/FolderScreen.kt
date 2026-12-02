package com.lightcella.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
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
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toIntRect
import coil3.compose.AsyncImage
import com.lightcella.app.Folder
import com.lightcella.app.FolderItem
import com.lightcella.core.BackupState
import com.lightcella.core.FolderRule
import com.lightcella.core.Pick
import kotlinx.coroutines.flow.collectLatest
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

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

/** A folder's grid and what its screen says of it, worked out off the main thread when it loads. */
class FolderView(
    val folderId: Long,
    val entries: List<GridEntry>,
    /** Where each item is in [entries], by media id. */
    val positions: Map<Long, Int>,
    /** The positions in [entries] of the items, in order. */
    val itemPositions: IntArray,
    val waiting: Int,
    val failed: Int,
    /** The items set by hand. */
    val picked: Set<Long>,
    /** The items deleted in the web app with no upload again. */
    val blocked: Set<Long>,
)

fun folderView(
    folderId: Long,
    items: List<FolderItem>,
    rule: FolderRule,
): FolderView {
    val entries = gridEntries(items, rule)
    val positions = HashMap<Long, Int>(items.size * 2)
    val itemPositions = IntArray(items.size)
    var n = 0
    entries.forEachIndexed { i, entry ->
        if (entry is GridEntry.Item) {
            positions[entry.item.id] = i
            itemPositions[n++] = i
        }
    }
    return FolderView(
        folderId,
        entries,
        positions,
        itemPositions,
        waiting = items.count { it.state == BackupState.PENDING },
        failed = items.count { it.state == BackupState.FAILED },
        picked = items.filter { it.pick != null }.mapTo(HashSet()) { it.id },
        blocked = items.filter { it.state == BackupState.BLOCKED }.mapTo(HashSet()) { it.id },
    )
}

/** A folder's items with its months, newest first, and the line of a Since rule before the first it leaves out. */
fun gridEntries(
    items: List<FolderItem>,
    rule: FolderRule,
): List<GridEntry> {
    val since = (rule as? FolderRule.Since)?.sinceMillis
    val zone = ZoneId.systemDefault()
    val entries = ArrayList<GridEntry>(items.size + 48)
    var month: YearMonth? = null
    var limitShown = false
    for (item in items) {
        if (since != null && !limitShown && item.takenMillis < since) {
            entries += GridEntry.Limit(since)
            limitShown = true
            month = null
        }
        val itemMonth = YearMonth.from(Instant.ofEpochMilli(item.takenMillis).atZone(zone))
        if (itemMonth != month) {
            // One month can show on both sides of the limit.
            entries += GridEntry.Month(Words.month(item.takenMillis), "$itemMonth $limitShown")
            month = itemMonth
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
    // Read again with the rest while on screen, and no longer once left.
    DisposableEffect(folderId) {
        model.openFolder(folderId)
        onDispose { model.closeFolder(folderId) }
    }
    FolderContent(
        state = state,
        folderId = folderId,
        view = view?.takeIf { it.folderId == folderId },
        onBack = onBack,
        onRule = model::setRule,
        onPick = { ids, pick -> model.setPick(ids, pick) },
        selected = model.selection,
    )
}

/** A folder's items, by month, each with its state; its rule on top; picked by hand with a long press. */
@Composable
fun FolderContent(
    state: HomeState,
    folderId: Long,
    /** Null while it loads. */
    view: FolderView?,
    onBack: () -> Unit,
    onRule: (Long, FolderRule) -> Unit,
    onPick: (Set<Long>, Pick?) -> Unit,
    /** Kept by the caller, so that it outlives a rotation however large it is. */
    selected: MutableState<Set<Long>> = remember { mutableStateOf(emptySet()) },
    /** For screenshots: the question about deleted items is open. */
    initiallyAsking: Boolean = false,
) {
    val folder = state.folders.firstOrNull { it.id == folderId }
    val rule = state.rules[folderId] ?: state.defaultRule
    var choosing by rememberSaveable { mutableStateOf(false) }
    val deletedSelected =
        remember(view, selected.value) {
            view?.blocked.orEmpty().filterTo(ArrayList()) {
                it in
                    selected.value
            }
        }
    // Back up these, with items deleted in the web app among them: asked first, about those then deleted.
    var asking by rememberSaveable { mutableStateOf<List<Long>?>(if (initiallyAsking) deletedSelected else null) }
    BackHandler(enabled = selected.value.isNotEmpty()) { selected.value = emptySet() }
    // Items deleted meanwhile are no longer selected.
    LaunchedEffect(view) {
        val positions = view?.positions ?: return@LaunchedEffect
        if (selected.value.any { it !in positions }) {
            selected.value =
                selected.value.filterTo(HashSet()) { it in positions }
        }
    }
    val pickedSelected =
        remember(view, selected.value) {
            val picked = view?.picked.orEmpty()
            val chosen = selected.value
            if (picked.size < chosen.size) picked.any { it in chosen } else chosen.any { it in picked }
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
                            if (pick == Pick.ALWAYS && deletedSelected.isNotEmpty()) {
                                asking = deletedSelected
                            } else {
                                onPick(selected.value, pick)
                                selected.value = emptySet()
                            }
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
                    if (folder != null) Muted(folderCount(folder, rule, view))
                }
            }
        when {
            view == null -> {
                header()
            }

            view.entries.isEmpty() -> {
                header()
                EmptyLine("No photos here any more.")
            }

            else -> {
                PhotoGrid(view, selected, header)
            }
        }
    }
    asking?.let { deleted ->
        val count = selected.value.size
        // "This was" or "these were" only when all of the selection was deleted; else how many of it.
        val which =
            when {
                deleted.size == 1 && count == 1 -> "This was"
                deleted.size == count -> "These were"
                deleted.size == 1 -> "1 of these was"
                else -> "${Words.count(deleted.size)} of these were"
            }
        AlertDialog(
            onDismissRequest = { asking = null },
            text = { Text("$which deleted in the web app. Back up anyway?") },
            confirmButton = {
                DialogButton("Back up anyway") {
                    asking = null
                    val others = selected.value - deleted.toSet()
                    onPick(deleted.toSet(), Pick.ANYWAY)
                    if (others.isNotEmpty()) onPick(others, Pick.ALWAYS)
                    selected.value = emptySet()
                }
            },
            dismissButton = { DialogButton("Cancel") { asking = null } },
        )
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

/** "30 of 32 backed up · 2 waiting", or how many there are in a folder that is off and how many are picked. */
private fun folderCount(
    folder: Folder,
    rule: FolderRule,
    view: FolderView?,
): String {
    val waiting = view?.waiting ?: 0
    val failed = view?.failed ?: 0
    val picked = view?.picked?.size ?: 0
    // A number keeps to its word when the line wraps.
    return listOfNotNull(
        countLine(folder, rule),
        if (waiting > 0) "${Words.count(waiting)} waiting" else null,
        if (failed > 0) "${Words.count(failed)} not backed up" else null,
        // Elsewhere the marks on the photos show them; in a folder that is off they are all that goes.
        if (picked > 0 && rule == FolderRule.Off) "${Words.count(picked)} picked" else null,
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
    view: FolderView,
    selected: MutableState<Set<Long>>,
    header: @Composable () -> Unit,
) {
    val grid = rememberLazyGridState()
    val drag = remember { DragSelect(grid, selected) }
    SideEffect { drag.view = view }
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
    val entries = view.entries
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

/**
 * A long press selects the item under it, and dragging on selects every item from there to the finger, as in a
 * gallery; taps are the items' own. After Android's photo grid sample. Items are told by id, so the grid may be
 * read again during a drag.
 */
private class DragSelect(
    private val grid: LazyGridState,
    private val selected: MutableState<Set<Long>>,
) {
    /** The grid as it is now. */
    var view: FolderView? = null

    /** How far the grid scrolls each frame: towards the edge the finger is held at, 0 away from them. */
    var speed by mutableFloatStateOf(0f)
    private var anchor: Long? = null
    private var current: Long? = null
    private var before = emptySet<Long>()
    private var finger = Offset.Zero

    /**
     * Watches touches before the items and the scrolling do: once a finger has stayed on an item for a long press,
     * its moves are the selection's, not a scroll's. The item handles the press itself (see [Cell]).
     */
    suspend fun detect(scope: PointerInputScope) =
        scope.awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val edge = 48.dp.toPx()
            // Null once the long press time is up with the finger down and still: anything else is not one.
            val notLong =
                withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    while (true) {
                        val change =
                            awaitPointerEvent(
                                PointerEventPass.Initial,
                            ).changes.firstOrNull { it.id == down.id }
                        if (change == null || !change.pressed) break
                        if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                    }
                    true
                }
            if (notLong != null) return@awaitEachGesture
            val id = idAt(down.position) ?: return@awaitEachGesture
            anchor = id
            current = id
            before = selected.value
            finger = down.position
            selected.value = before + id
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                if (change == null || !change.pressed) break
                change.consume()
                finger = change.position
                speed =
                    when {
                        finger.y > size.height - edge -> (finger.y - (size.height - edge)) / 3
                        finger.y < edge -> -(edge - finger.y) / 3
                        else -> 0f
                    }
                extend()
            }
            anchor = null
            speed = 0f
        }

    /** Selects from where the drag started to the item under the finger. */
    fun extend() {
        val from = anchor ?: return
        val to = idAt(finger) ?: return
        if (to == current) return
        current = to
        selected.value = before + between(from, to)
    }

    private fun idAt(point: Offset): Long? =
        grid.layoutInfo.visibleItemsInfo
            .find { it.size.toIntRect().contains(point.round() - it.offset) }
            ?.key as? Long

    private fun between(
        a: Long,
        b: Long,
    ): Set<Long> {
        val view = view ?: return emptySet()
        val pa = view.positions[a] ?: return emptySet()
        val pb = view.positions[b] ?: return emptySet()
        val from = view.itemPositions.binarySearch(minOf(pa, pb))
        val to = view.itemPositions.binarySearch(maxOf(pa, pb))
        return (from..to).mapTo(HashSet()) { (view.entries[view.itemPositions[it]] as GridEntry.Item).item.id }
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
        BackupState.BLOCKED -> "deleted in the web app"
        BackupState.EXCLUDED -> "left out"
    }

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
            Pick.ALWAYS, Pick.ANYWAY -> "Always"
            Pick.NEVER -> "Never"
            null -> null
        }
    val description =
        listOfNotNull(
            if (item.thumbnail.video) "Video" else "Photo",
            Words.day(item.takenMillis),
            stateWords(item),
            when (item.pick) {
                Pick.ALWAYS, Pick.ANYWAY -> "set to always back up"
                Pick.NEVER -> "set to never back up"
                null -> null
            },
        ).joinToString(", ")
    Box(
        Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(4.dp))
            .background(colors.surfaceContainerHigh)
            // A long press is not a tap: let go, it leaves the item it selected selected.
            .combinedClickable(onLongClickLabel = "Select", onLongClick = onLongClick, onClick = onClick)
            .semantics {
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
    modifier: Modifier,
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
