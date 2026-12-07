package com.lightcella.app.data

import android.app.Application
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.lightcella.core.BackupRecord
import com.lightcella.core.BackupState
import com.lightcella.core.FolderRule
import com.lightcella.core.Pick
import com.lightcella.core.ScanPosition
import com.lightcella.core.ScannedMedia
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
// A plain application: the app's own would open the same database as it starts.
@Config(application = Application::class)
class DatabaseRulesTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    private fun media(
        id: Long,
        folder: Long,
    ) = ScannedMedia(id, "external_primary", folder, "F$folder", false, "IMG_$id.jpg", 0, id, id, 10)

    private fun BackupDatabase.add(record: BackupRecord) =
        saveScan(listOf(record), emptyList(), ScanPosition("v", 1, 0), emptyMap())

    @Test
    fun aRunDoesNotWriteOverAFileAScanChangedOrDropped() {
        val db = BackupDatabase(context)
        db.add(BackupRecord(media(1, 2), 0))
        db.add(BackupRecord(media(2, 2), 0))
        val read = db.find(1)!!
        val edited = read.copy(media = read.media.copy(generation = 50))
        db.add(edited)
        db.save(read.copy(state = BackupState.UPLOADED))
        db.saveAnswered(read.copy(state = BackupState.UPLOADED))
        assertEquals(edited, db.find(1))
        val gone = db.find(2)!!
        db.saveScan(emptyList(), listOf(2L), ScanPosition("v", 1, 0), emptyMap())
        db.save(gone.copy(state = BackupState.UPLOADED))
        db.saveAnswered(gone.copy(state = BackupState.UPLOADED))
        assertEquals(null, db.find(2))
        db.close()
    }

    @Test
    fun aFolderKnowsItsSizeAndWhatItsRuleTakesIn() {
        val db = BackupDatabase(context)
        db.add(BackupRecord(media(1, 2), 0))
        db.add(BackupRecord(media(2, 2), 0))
        val off = db.folders().single()
        assertEquals(20L to 0L, off.bytes to off.includedBytes)
        db.setRule(2, FolderRule.Everything)
        val all = db.folders().single()
        assertEquals(20L to 20L, all.bytes to all.includedBytes)
        db.close()
    }

    @Test
    fun requeuingWhatWasSentKeepsTheHashesThePicksAndTheBlocked() {
        val db = BackupDatabase(context)
        for (id in 1L..3L) db.add(BackupRecord(media(id, 2), 0))
        db.setRule(2, FolderRule.Everything)
        val sent = db.find(1)!!.copy(state = BackupState.UPLOADED, contentHash = "h1", size = 7, photoId = 5)
        db.save(sent)
        db.save(db.find(2)!!.copy(state = BackupState.BLOCKED, contentHash = "h2", size = 7))
        db.save(db.find(3)!!.copy(state = BackupState.UPLOADED, contentHash = "h3", size = 7))
        db.setPick(listOf(3L), Pick.ALWAYS)
        db.requeueSent()
        assertEquals(sent.copy(state = BackupState.PENDING), db.find(1))
        assertEquals(BackupState.BLOCKED, db.find(2)!!.state)
        assertEquals(Pick.ALWAYS, db.find(3)!!.pick)
        assertEquals(BackupState.PENDING, db.find(3)!!.state)
        db.close()
    }

    @Test
    fun requeuingWhatWasSentLeavesWhatTheRulesLeaveOutSent() {
        val db = BackupDatabase(context)
        db.add(BackupRecord(media(1, 2), 0))
        db.save(db.find(1)!!.copy(state = BackupState.UPLOADED, contentHash = "h1", size = 7))
        db.setRule(2, FolderRule.Off)
        db.requeueSent()
        assertEquals(BackupState.UPLOADED, db.find(1)!!.state)
        db.close()
    }

    @Test
    fun recordsAreReadAPageAtATimeByMediaId() {
        val db = BackupDatabase(context)
        db.saveScan(
            (1L..7L).map { BackupRecord(media(it * 3, 2), 0) },
            emptyList(),
            ScanPosition("v", 1, 0),
            emptyMap(),
        )
        assertEquals(listOf(3L, 6L, 9L), db.records(0, 3).map { it.mediaId })
        assertEquals(listOf(12L, 15L, 18L), db.records(9, 3).map { it.mediaId })
        assertEquals(listOf(21L), db.records(18, 3).map { it.mediaId })
        assertEquals(emptyList<Long>(), db.records(21, 3).map { it.mediaId })
        assertEquals(db.find(6), db.records(3, 1).single())
        db.close()
    }

    @Test
    fun requeuingWhatWasSentTakesMoreThanOneBatch() {
        val db = BackupDatabase(context)
        val ids = 1L..1300L
        db.saveScan(ids.map { BackupRecord(media(it, 2), 0) }, emptyList(), ScanPosition("v", 1, 0), emptyMap())
        db.setRule(2, FolderRule.Everything)
        for (id in ids) {
            val state = if (id % 3 == 0L) BackupState.BLOCKED else BackupState.UPLOADED
            db.save(db.find(id)!!.copy(state = state, contentHash = "h$id", size = 7))
        }
        db.requeueSent()
        for (id in ids) {
            val record = db.find(id)!!
            assertEquals("id $id", if (id % 3 == 0L) BackupState.BLOCKED else BackupState.PENDING, record.state)
            assertEquals("h$id", record.contentHash)
        }
        db.close()
    }

    /** The schema of [version], as an install of that version has it. */
    private fun asVersion(
        raw: SQLiteDatabase,
        version: Int,
    ) {
        raw.execSQL("DROP INDEX records_folder")
        raw.execSQL("CREATE INDEX records_folder ON records (folder_id)")
        raw.execSQL("ALTER TABLE records DROP COLUMN pick")
        if (version < 2) raw.execSQL("ALTER TABLE records DROP COLUMN folder_path")
        raw.version = version
    }

    @Test
    fun aStaleWaitingCopyDoesNotUndoOff() {
        val db = BackupDatabase(context)
        db.setRule(2, FolderRule.Everything)
        db.add(BackupRecord(media(1, 2), 0))
        assertEquals(BackupState.PENDING, db.find(1)!!.state)
        val stale = db.find(1)!!
        db.setRule(2, FolderRule.Off)
        assertEquals(BackupState.EXCLUDED, db.find(1)!!.state)
        db.save(stale.copy(contentHash = "x"))
        assertEquals(BackupState.EXCLUDED, db.find(1)!!.state)
        db.saveScan(listOf(stale), emptyList(), ScanPosition("v", 1, 0), emptyMap())
        assertEquals(BackupState.EXCLUDED, db.find(1)!!.state)
        // Uploaded stays uploaded whatever the rule.
        db.save(stale.copy(state = BackupState.UPLOADED))
        assertEquals(BackupState.UPLOADED, db.find(1)!!.state)
        db.close()
    }

    @Test
    fun upgradeFixesRecordsLeftWaiting() {
        val db = BackupDatabase(context)
        db.add(BackupRecord(media(1, 2), 0))
        assertEquals(BackupState.EXCLUDED, db.find(1)!!.state)
        // As an earlier version could leave it: waiting in a folder that is off, at database version 2.
        val raw = db.writableDatabase
        raw.update("records", ContentValues().apply { put("state", BackupState.PENDING.code) }, null, null)
        asVersion(raw, 2)
        db.close()
        val reopened = BackupDatabase(context)
        assertEquals(BackupState.EXCLUDED, reopened.find(1)!!.state)
        reopened.close()
    }

    @Test
    fun newFoldersRuleKeepsTheFoldersThere() {
        val db = BackupDatabase(context)
        db.add(BackupRecord(media(1, 2), 0))
        db.setRule(null, FolderRule.Everything)
        assertEquals(BackupState.EXCLUDED, db.find(1)!!.state)
        assertEquals(FolderRule.Off, db.rules()[2])
        db.add(BackupRecord(media(5, 9), 0))
        assertEquals(BackupState.PENDING, db.find(5)!!.state)
        db.close()
    }

    @Test
    fun upgradeAsksForAFullListing() {
        val db = BackupDatabase(context)
        db.saveScan(emptyList(), emptyList(), ScanPosition("v", 5, 1_800_000_000), emptyMap())
        asVersion(db.writableDatabase, 3)
        db.close()
        val reopened = BackupDatabase(context)
        assertEquals(0L, reopened.scanPosition()!!.fullScanAt)
        assertEquals(5L, reopened.scanPosition()!!.generation)
        reopened.close()
    }

    @Test
    fun aPickOutlivesStaleWritesAndMovesWithAnIndexRebuild() {
        val db = BackupDatabase(context)
        db.setRule(2, FolderRule.Everything)
        db.saveScan(
            listOf(BackupRecord(media(1, 2), 0), BackupRecord(media(2, 2), 0)),
            emptyList(),
            ScanPosition("v", 1, 0),
            emptyMap(),
        )
        val stale = db.find(1)!!
        db.setPick(listOf(1L), Pick.NEVER)
        assertEquals(BackupState.EXCLUDED, db.find(1)!!.state)
        db.save(stale.copy(contentHash = "x"))
        assertEquals(Pick.NEVER, db.find(1)!!.pick)
        assertEquals(BackupState.EXCLUDED, db.find(1)!!.state)
        db.saveScan(listOf(stale), emptyList(), ScanPosition("v", 2, 0), mapOf(1L to 1L))
        assertEquals(Pick.NEVER, db.find(1)!!.pick)
        // Another index: the scan carried the pick to the file's new id, and id 2 is another file.
        db.saveScan(
            listOf(db.find(1)!!.copy(media = media(7, 2)), BackupRecord(media(2, 2), 0)),
            listOf(1L),
            ScanPosition("w", 1, 0),
            mapOf(7L to 1L, 2L to 2L),
        )
        assertEquals(Pick.NEVER, db.find(7)!!.pick)
        assertEquals(null, db.find(2)!!.pick)
        db.setPick(listOf(7L), null)
        assertEquals(BackupState.PENDING, db.find(7)!!.state)
        db.close()
    }

    @Test
    fun aFolderListsItsItemsNewestFirstWithItsLatestAsCover() {
        val db = BackupDatabase(context)
        db.setRule(2, FolderRule.Off)
        db.saveScan((1L..3L).map { BackupRecord(media(it, 2), 0) }, emptyList(), ScanPosition("v", 1, 0), emptyMap())
        db.setPick(listOf(2L), Pick.ALWAYS)
        val items = db.folderItems(2)
        assertEquals(listOf(3L, 2L, 1L), items.map { it.id })
        assertEquals(Pick.ALWAYS, items[1].pick)
        assertEquals(BackupState.PENDING, items[1].state)
        val folder = db.folders().single()
        assertEquals(1, folder.included)
        assertEquals("3", folder.cover!!.uri.lastPathSegment)
        db.close()
    }

    @Test
    fun upgradeFromFourKeepsRecords() {
        val db = BackupDatabase(context)
        db.add(BackupRecord(media(1, 2), 0))
        asVersion(db.writableDatabase, 4)
        db.close()
        val reopened = BackupDatabase(context)
        assertEquals(null, reopened.find(1)!!.pick)
        reopened.setPick(listOf(1L), Pick.ALWAYS)
        assertEquals(BackupState.PENDING, reopened.find(1)!!.state)
        reopened.close()
    }

    @Test
    fun removeDropsTheRecordsOfManyIdsAndKeepsTheOthers() {
        val db = BackupDatabase(context)
        db.saveScan((1L..3L).map { BackupRecord(media(it, 2), 0) }, emptyList(), ScanPosition("v", 1, 0), emptyMap())
        // More ids than one statement takes, most of them not there.
        db.remove((1L..1200L).filter { it != 3L })
        assertEquals(null, db.find(1))
        assertEquals(null, db.find(2))
        assertEquals(3L, db.find(3)!!.mediaId)
        db.close()
    }

    @Test
    fun pendingCountsReadyWhatWaitedWhatWasStartedAndWhatWasPicked() {
        val db = BackupDatabase(context)
        db.setRule(2, FolderRule.Everything)
        db.add(BackupRecord(media(1, 2).copy(mtimeSeconds = 10), firstSeenAt = 10))
        db.add(BackupRecord(media(2, 2).copy(mtimeSeconds = 11), firstSeenAt = 11))
        db.add(BackupRecord(media(3, 2).copy(mtimeSeconds = 99), firstSeenAt = 99, contentHash = "h", size = 1))
        db.add(BackupRecord(media(4, 2).copy(mtimeSeconds = 99), firstSeenAt = 99, sessionId = "s"))
        db.add(BackupRecord(media(5, 2).copy(mtimeSeconds = 99), firstSeenAt = 99))
        db.add(BackupRecord(media(6, 2).copy(mtimeSeconds = 99), firstSeenAt = 99))
        db.setPick(listOf(5L), Pick.ALWAYS)
        db.setPick(listOf(6L), Pick.NEVER)
        db.save(db.find(1)!!.copy(state = BackupState.UPLOADED))
        // 2 (not yet), 6 (never) are not ready; 1 is no longer pending.
        assertEquals(3, db.pending(10).ready)
        assertEquals(4, db.pending(11).ready)
        assertEquals(4, db.pending(11).total)
        db.close()
    }

    @Test
    fun pendingFirstToRipenIsTheEarliestModificationTimeOfWhatMustStillWait() {
        val db = BackupDatabase(context)
        db.setRule(2, FolderRule.Everything)
        db.add(BackupRecord(media(1, 2).copy(mtimeSeconds = 10), firstSeenAt = 10))
        db.add(BackupRecord(media(2, 2).copy(mtimeSeconds = 30), firstSeenAt = 30))
        db.add(BackupRecord(media(3, 2).copy(mtimeSeconds = 20), firstSeenAt = 20, contentHash = "h", size = 1))
        db.add(BackupRecord(media(4, 2).copy(mtimeSeconds = 25), firstSeenAt = 25))
        db.setPick(listOf(4L), Pick.ALWAYS)
        assertEquals(30L, db.pending(10).firstToRipen)
        assertEquals(30L, db.pending(29).firstToRipen)
        assertEquals(null, db.pending(30).firstToRipen)
        db.close()
    }

    @Test
    fun pendingFirstToRipenAlsoCountsWhatWasFirstSeenAfterTheLastRunWhateverItsDate() {
        val db = BackupDatabase(context)
        db.setRule(2, FolderRule.Everything)
        // Ready, dated long ago: seen before the run at 50 it is left over, after it is new.
        db.add(BackupRecord(media(1, 2).copy(mtimeSeconds = 10), firstSeenAt = 40))
        db.add(BackupRecord(media(2, 2).copy(mtimeSeconds = 20), firstSeenAt = 60))
        assertEquals(null, db.pending(30).firstToRipen)
        assertEquals(20L, db.pending(30, seenAfter = 50).firstToRipen)
        db.close()
    }

    @Test
    fun anywayUndoesADeleteInTheWebAppOnceThenIsAlways() {
        val db = BackupDatabase(context)
        db.setRule(2, FolderRule.Everything)
        db.add(BackupRecord(media(1, 2), 0, state = BackupState.BLOCKED))
        db.setPick(listOf(1L), Pick.ALWAYS)
        assertEquals(BackupState.BLOCKED, db.find(1)!!.state)
        db.setPick(listOf(1L), Pick.ANYWAY)
        assertEquals(BackupState.PENDING, db.find(1)!!.state)
        val read = db.find(1)!!
        db.saveAnswered(read.copy(state = BackupState.UPLOADED))
        assertEquals(Pick.ALWAYS, db.find(1)!!.pick)
        assertEquals(BackupState.UPLOADED, db.find(1)!!.state)
        // An answer to a request made before the user changed the pick leaves the new pick alone.
        db.setPick(listOf(1L), Pick.NEVER)
        db.saveAnswered(read.copy(state = BackupState.UPLOADED))
        assertEquals(Pick.NEVER, db.find(1)!!.pick)
        db.close()
    }

    @Test
    fun videosOffLeavesThemOutUntilTurnedBackOn() {
        val db = BackupDatabase(context)
        db.setRule(null, FolderRule.Everything)
        db.add(BackupRecord(media(1, 2).copy(video = true), 0))
        db.add(BackupRecord(media(2, 2), 0))
        db.setVideos(false)
        assertEquals(BackupState.EXCLUDED, db.find(1)!!.state)
        assertEquals(BackupState.PENDING, db.find(2)!!.state)
        // A scan or a run writing it back leaves it out too.
        db.save(db.find(1)!!.copy(state = BackupState.PENDING))
        assertEquals(BackupState.EXCLUDED, db.find(1)!!.state)
        db.setVideos(true)
        assertEquals(BackupState.PENDING, db.find(1)!!.state)
        db.close()
    }
}
