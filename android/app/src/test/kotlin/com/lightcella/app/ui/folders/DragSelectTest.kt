package com.lightcella.app.ui.folders

import android.net.Uri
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
import com.lightcella.app.AppState
import com.lightcella.app.data.Folder
import com.lightcella.app.data.FolderItem
import com.lightcella.app.data.Thumbnail
import com.lightcella.app.ui.common.LightcellaTheme
import com.lightcella.core.BackupState
import com.lightcella.core.FolderRule
import com.lightcella.core.Pick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    private fun show(
        shown: List<FolderItem> = items,
        onPick: (Set<Long>, Pick?) -> Unit = { _, _ -> },
    ) {
        rule.setContent {
            LightcellaTheme { FolderContent(state, 6, folderView(6, shown, FolderRule.Off), {}, { _, _ -> }, onPick) }
        }
        rule.waitForIdle()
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
    fun backingUpDeletedPhotosAsksThenPicksThemAnyway() {
        val picks = mutableListOf<Pair<Set<Long>, Pick?>>()
        // The second was deleted in the web app.
        val shown =
            items.mapIndexed { i, it ->
                if (i ==
                    1
                ) {
                    FolderItem(it.id, it.thumbnail, it.takenMillis, BackupState.BLOCKED, null)
                } else {
                    it
                }
            }
        show(shown) { ids, pick -> picks += ids to pick }
        photos()[0].performClick()
        photos()[1].performClick()
        rule.onNodeWithText("Back up these").performClick()
        rule.onNodeWithText("1 of these was deleted in the web app. Back up anyway?").assertExists()
        rule.onNodeWithText("Cancel").performClick()
        assertTrue(picks.isEmpty())
        rule.onNodeWithText("2 selected").assertExists()
        rule.onNodeWithText("Back up these").performClick()
        rule.onNodeWithText("Back up anyway").performClick()
        assertEquals(listOf(setOf(4001L) to Pick.ANYWAY, setOf(4000L) to Pick.ALWAYS), picks)
    }
}
