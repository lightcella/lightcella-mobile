package com.lightcella.app.ui.folders

import android.net.Uri
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.paging.LoadState
import androidx.paging.LoadState.NotLoading
import androidx.paging.LoadStates
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import com.lightcella.app.AppState
import com.lightcella.app.data.Folder
import com.lightcella.app.data.FolderCounts
import com.lightcella.app.data.FolderItem
import com.lightcella.app.data.Thumbnail
import com.lightcella.app.ui.common.LightcellaTheme
import com.lightcella.core.BackupState
import com.lightcella.core.Pick
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Selecting in a folder's grid: a phone-sized screen, twelve photos, all off but the fourth. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h860dp-xxhdpi")
class DragSelectTest {
    @get:Rule
    val rule = createComposeRule()

    private fun thumb(id: Long) = Thumbnail(Uri.parse("content://media/external_primary/images/media/$id"), false, 0)

    private val items =
        (0..11).map { i ->
            val uploaded = i == 3
            FolderItem(
                4000L + i,
                thumb(4000L + i),
                1_712_000_000_000L - i * 3_600_000L,
                if (uploaded) BackupState.UPLOADED else BackupState.EXCLUDED,
                if (uploaded) Pick.ALWAYS else null,
            )
        }

    private val state = AppState(folders = listOf(Folder(6, "Japon", "Pictures/Japon", false, 12, 1, included = 1)))

    /** What the screen was told: the picks it was asked for and the answers to the question. */
    private val picks = mutableListOf<Pick?>()
    private val answers = mutableListOf<Boolean>()

    private fun show(
        shown: List<FolderItem> = items,
        asking: DeletedQuestion? = null,
        /** What the grid is given instead of the photos, to show a folder that has none or could not be read. */
        data: PagingData<GridEntry>? = null,
        selected: MutableState<Set<Long>> = mutableStateOf(emptySet()),
        /** What the database says is between two photos; the test can hold it back. */
        range: suspend (Long, Long) -> Set<Long> = { a, b -> inOrder(shown, a, b) },
    ) {
        rule.setContent {
            val entries =
                flowOf(data ?: PagingData.from(shown.map<FolderItem, GridEntry> { GridEntry.Item(it) }))
                    .collectAsLazyPagingItems()
            LightcellaTheme {
                FolderContent(
                    state = state,
                    folderId = 6,
                    entries = entries,
                    counts = FolderCounts(0, 0, 1),
                    canUndo = false,
                    asking = asking,
                    onBack = {},
                    onRule = { _, _ -> },
                    onPick = { picks += it },
                    onAnswer = { answers += it },
                    between = range,
                    selected = selected,
                )
            }
        }
        rule.waitForIdle()
    }

    /** The items from [a] to [b] in the grid's order, as the database gives them. */
    private fun inOrder(
        shown: List<FolderItem>,
        a: Long,
        b: Long,
    ): Set<Long> {
        val ids = shown.map { it.id }
        return ids.subList(minOf(ids.indexOf(a), ids.indexOf(b)), maxOf(ids.indexOf(a), ids.indexOf(b)) + 1).toSet()
    }

    private fun photos() = rule.onAllNodesWithContentDescription("Photo", substring = true)

    @Test
    fun aLongPressSelectsThePhotoUnderTheFinger() {
        show()
        photos()[0].performTouchInput { longClick() }
        photos()[0].assertIsOn()
        photos()[1].assertIsOff()
        rule.onNodeWithText("1 selected").assertExists()
    }

    @Test
    fun aLongPressOnTheLastPhotoSelectsIt() {
        show()
        photos()[11].performTouchInput { longClick() }
        photos()[11].assertIsOn()
        rule.onNodeWithText("1 selected").assertExists()
    }

    @Test
    fun aLongPressThenADragSelectsTheRange() {
        show()
        val from = photos()[1].fetchSemanticsNode().boundsInRoot.center
        val to = photos()[6].fetchSemanticsNode().boundsInRoot.center
        rule.onRoot().performTouchInput {
            down(from)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            moveTo(Offset((from.x + to.x) / 2, (from.y + to.y) / 2))
            moveTo(to)
            up()
        }
        rule.onNodeWithText("6 selected").assertExists()
        photos()[0].assertIsOff()
        photos()[1].assertIsOn()
        photos()[6].assertIsOn()
        photos()[7].assertIsOff()
    }

    @Test
    fun aRangeStillBeingReadWhenTheSelectionIsClearedDoesNotBringItBack() {
        val selected = mutableStateOf(emptySet<Long>())
        val held = CompletableDeferred<Unit>()
        show(selected = selected) { a, b ->
            held.await()
            inOrder(items, a, b)
        }
        val from = photos()[1].fetchSemanticsNode().boundsInRoot.center
        val to = photos()[6].fetchSemanticsNode().boundsInRoot.center
        rule.onRoot().performTouchInput {
            down(from)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            moveTo(to)
            up()
        }
        // The finger is up, the range is not back yet: Back clears the selection.
        rule.runOnIdle { selected.value = emptySet() }
        held.complete(Unit)
        rule.waitForIdle()
        assertEquals(emptySet<Long>(), selected.value)
    }

    @Test
    fun aDragKeepsGoingWhenItsQueriesAreSlowerThanTheFinger() {
        val selected = mutableStateOf(emptySet<Long>())
        // Each range is read when the test lets it: a query slower than the finger.
        val release = Channel<Unit>(Channel.UNLIMITED)
        show(selected = selected) { a, b ->
            release.receive()
            inOrder(items, a, b)
        }
        val from = photos()[1].fetchSemanticsNode().boundsInRoot.center
        val near = photos()[3].fetchSemanticsNode().boundsInRoot.center
        val far = photos()[6].fetchSemanticsNode().boundsInRoot.center
        rule.onRoot().performTouchInput {
            down(from)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            // The finger reaches a second photo before the first query is back.
            moveTo(near)
            moveTo(far)
        }
        // The first query finishes: what it read shows now, with the finger still down, and not only at the end.
        release.trySend(Unit)
        rule.waitForIdle()
        assertEquals(setOf(4001L, 4002L, 4003L), selected.value)
        release.trySend(Unit)
        rule.waitForIdle()
        assertEquals((4001L..4006L).toSet(), selected.value)
        rule.onRoot().performTouchInput { up() }
    }

    @Test
    fun aFolderWithNoPhotosSaysSo() {
        show(data = PagingData.empty(LoadStates(NotLoading(true), NotLoading(true), NotLoading(true))))
        rule.onNodeWithText("No photos here any more.").assertExists()
    }

    @Test
    fun aFolderThatCouldNotBeReadIsNotSaidToBeEmpty() {
        val failed = LoadState.Error(IllegalStateException("disk"))
        show(data = PagingData.empty(LoadStates(failed, NotLoading(false), NotLoading(false))))
        rule.onNodeWithText("No photos here any more.").assertDoesNotExist()
        rule.onNodeWithText("This folder could not be read. Try again later.").assertExists()
    }

    @Test
    fun aSwipeScrollsAndSelectsNothing() {
        show()
        rule.onRoot().performTouchInput { swipeUp() }
        rule.onNodeWithText("selected", substring = true).assertDoesNotExist()
    }

    @Test
    fun aTapSelectsAndASecondTapUnselects() {
        show()
        photos()[2].performClick()
        photos()[2].assertIsOn()
        rule.onNodeWithText("1 selected").assertExists()
        photos()[2].performClick()
        photos()[2].assertIsOff()
        rule.onNodeWithText("selected", substring = true).assertDoesNotExist()
    }

    @Test
    fun backingUpThePhotosSelectedHandsThePickToTheModel() {
        show()
        photos()[0].performClick()
        photos()[1].performClick()
        rule.onNodeWithText("Back up these").performClick()
        assertEquals(listOf<Pick?>(Pick.ALWAYS), picks)
    }

    @Test
    fun theQuestionAboutDeletedPhotosIsAnsweredToTheModel() {
        show(asking = DeletedQuestion(setOf(4000L, 4001L), setOf(4001L)))
        rule.onNodeWithText("1 of these was deleted in the web app. Back up anyway?").assertExists()
        rule.onNodeWithText("Cancel").performClick()
        assertEquals(listOf(false), answers)
    }

    @Test
    fun backingUpAnywayIsAnsweredYes() {
        show(asking = DeletedQuestion(setOf(4000L, 4001L), setOf(4001L)))
        rule.onNodeWithText("Back up anyway").performClick()
        assertEquals(listOf(true), answers)
    }
}
