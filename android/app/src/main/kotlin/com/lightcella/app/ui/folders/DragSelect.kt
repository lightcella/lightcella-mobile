package com.lightcella.app.ui.folders

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.toIntRect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * A long press selects the item under it, and dragging on selects every item from there to the finger, as in a
 * gallery; taps are the items' own. After Android's photo grid sample. Items are told by id, so the grid may be
 * read again during a drag, and the items from one to another are [between]'s to say: most of them are not loaded.
 */
internal class DragSelect(
    private val grid: LazyGridState,
    private val selected: MutableState<Set<Long>>,
    private val between: suspend (Long, Long) -> Set<Long>,
    private val scope: CoroutineScope,
) {
    /** How far the grid scrolls each frame: towards the edge the finger is held at, 0 away from them. */
    var speed by mutableFloatStateOf(0f)
    private var anchor: Long? = null
    private var current: Long? = null
    private var before = emptySet<Long>()
    private var finger = Offset.Zero

    /**
     * The photo the range is wanted up to, and the job reading ranges: one query at a time, then the latest target.
     * Asking again at each photo, and cancelling the query before, would never let one finish if the finger is faster.
     */
    private var wanted: Long? = null
    private var reading: Job? = null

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
            reading?.cancel()
            wanted = null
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
        wanted = to
        // The job running takes this target when its query is done.
        if (reading?.isActive == true) return
        val chosen = before
        // What the selection was when asked: if it is not that, the user cleared or changed it since (Back, a tap).
        var asked = selected.value
        reading =
            scope.launch {
                while (true) {
                    val target = wanted ?: break
                    wanted = null
                    val range = chosen + between(from, target)
                    if (selected.value != asked) {
                        wanted = null
                        break
                    }
                    selected.value = range
                    asked = range
                }
            }
    }

    private fun idAt(point: Offset): Long? =
        grid.layoutInfo.visibleItemsInfo
            .find { it.size.toIntRect().contains(point.round() - it.offset) }
            ?.key as? Long
}
