package com.lightcella.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaSyncTest {
    private val store = MemoryStore()
    private val mounted = setOf("external_primary")

    private fun item(
        id: Long,
        generation: Long = id,
        name: String = "IMG_$id.jpg",
        size: Long = 100,
        mtime: Long = 1000,
        folder: Long = 1,
        volume: String = "external_primary",
        trashed: Boolean = false,
    ) = ScannedMedia(
        id,
        volume,
        folder,
        "Camera",
        false,
        name,
        mtime,
        takenMillis = id * 1000,
        generation,
        size,
        trashed = trashed,
    )

    private fun sync(
        vararg items: ScannedMedia,
        now: Long = 100_000,
        index: String = "v1",
        generations: Boolean = true,
    ): Long? {
        var asked: Long? = null
        MediaSync(store, index, generations, now).sync(mounted) { since, after, limit ->
            asked = since
            items.filter { it.generation > since && it.mediaId > after }.sortedBy { it.mediaId }.take(limit)
        }
        return asked
    }

    @Test
    fun theNextListingGoesOnFromWhereTheGenerationsStoodAtTheStart() {
        // The generations stood at 99 when the listing began, and item 2 is newer (101). The position stays at 99, so
        // a change made after the start, such as one behind the cursor at 100, is found by the next listing.
        val items = listOf(item(1, generation = 10), item(2, generation = 101))
        MediaSync(store, "v1", true, 100_000).sync(mounted, startGeneration = 99) { since, after, limit ->
            items.filter { it.generation > since && it.mediaId > after }.sortedBy { it.mediaId }.take(limit)
        }
        assertEquals(99L, store.scanPosition()!!.generation)
        assertEquals(99L, sync(now = 100_100))
    }

    @Test
    fun withoutGenerationsTheNextListingGoesOnFromTheClockAtTheStart() {
        // A photo copied with an old date, added after page one was read, and a newer one on page two.
        val items = listOf(item(1, generation = 90_000), item(2, generation = 100_050))
        MediaSync(store, "v1", false, 100_000).sync(mounted, startGeneration = 100_000) { since, after, limit ->
            items.filter { it.generation > since && it.mediaId > after }.sortedBy { it.mediaId }.take(limit)
        }
        assertEquals(100_000L, store.scanPosition()!!.generation)
    }

    @Test
    fun aClockSetBackDoesNotLeaveThePositionAheadOfIt() {
        val items = listOf(item(1, generation = 50_000))

        fun listing(
            now: Long,
            start: Long,
        ) = MediaSync(store, "v1", false, now).sync(mounted, startGeneration = start) { since, after, limit ->
            items.filter { it.generation > since && it.mediaId > after }.take(limit)
        }
        // The clock was a day ahead at the first listing, then set right.
        listing(now = 100_000, start = 186_400)
        listing(now = 100_100, start = 100_100)
        assertEquals(100_100L, store.scanPosition()!!.generation)
    }

    private fun hashed(id: Long) =
        store.save(store.find(id)!!.copy(state = BackupState.UPLOADED, contentHash = "h$id", size = 100))

    @Test
    fun storesNewItemsAsTheRulesSay() {
        store.saveRule(2, FolderRule.Off)
        sync(item(1), item(2, folder = 2))
        assertEquals(BackupState.PENDING, store.find(1)!!.state)
        assertEquals(BackupState.EXCLUDED, store.find(2)!!.state)
        assertEquals(100_000L, store.find(1)!!.firstSeenAt)
    }

    /** A camera with the wrong clock: its photo must not wait until a date that is still to come. */
    @Test
    fun aPhotoDatedAheadOfTheClockWaitsFromWhenItWasSeen() {
        sync(item(1, mtime = 200_000), now = 100_000)
        assertFalse(store.find(1)!!.isReady(99_999))
        assertTrue(store.find(1)!!.isReady(100_000))
    }

    @Test
    fun aFileFoundWithAnOldDateDoesNotWait() {
        sync(item(1, mtime = 50_000), now = 100_000)
        assertTrue(store.find(1)!!.isReady(50_000))
    }

    @Test
    fun listsOnlyWhatChangedWithinADay() {
        sync(item(1), item(2))
        assertEquals(2L, sync(item(1), item(2), item(3), now = 100_100))
        assertEquals(3, store.records.size)
        // A day later, the whole index again.
        assertEquals(0L, sync(item(1), item(2), item(3), now = 100_000 + 24 * 3600 + 1))
    }

    @Test
    fun keepsTheHashWhenOnlyMetadataChanged() {
        sync(item(1))
        hashed(1)
        sync(item(1, generation = 5), now = 100_100)
        val record = store.find(1)!!
        assertEquals(BackupState.UPLOADED, record.state)
        assertEquals("h1", record.contentHash)
        assertEquals(5L, record.media.generation)
    }

    @Test
    fun keepsTheHashOfARenamedItem() {
        sync(item(1))
        hashed(1)
        sync(item(1, generation = 5, name = "renamed.jpg"), now = 100_100)
        assertEquals("h1", store.find(1)!!.contentHash)
        assertEquals("renamed.jpg", store.find(1)!!.media.name)
    }

    @Test
    fun sendsAnItemAgainWhenItsBytesChanged() {
        sync(item(1))
        hashed(1)
        sync(item(1, generation = 5, size = 200), now = 100_100)
        val record = store.find(1)!!
        assertEquals(BackupState.PENDING, record.state)
        assertNull(record.contentHash)
        // Still the item first seen then, for a From now on rule.
        assertEquals(100_000L, record.firstSeenAt)
    }

    @Test
    fun anItemMovedToTheTrashIsGoneAtOnce() {
        sync(item(1), item(2))
        // Within the day: a listing of what changed, which the trash changes.
        sync(item(1), item(2, generation = 5, trashed = true), now = 100_100)
        assertNull(store.find(2))
        assertTrue(store.find(1) != null)
        // And it is not listed again as changed.
        assertEquals(5L, sync(item(1), now = 100_200))
    }

    @Test
    fun dropsItemsGoneFromAMountedVolumeOnly() {
        sync(item(1), item(2, volume = "sdcard"))
        sync(now = 200_000)
        assertNull(store.find(1))
        assertEquals(setOf(2L), store.records.keys)
    }

    @Test
    fun followsAFileToANewIdInAnotherIndex() {
        sync(item(1), item(2))
        hashed(1)
        // The index was rebuilt: the same file under id 7, and id 2 is another file now.
        sync(
            item(7, generation = 1, name = "IMG_1.jpg"),
            item(2, generation = 2, name = "other.jpg"),
            index = "v2",
            now = 100_100,
        )
        assertNull(store.find(1))
        assertEquals("h1", store.find(7)!!.contentHash)
        assertEquals(BackupState.UPLOADED, store.find(7)!!.state)
        assertEquals(BackupState.PENDING, store.find(2)!!.state)
        assertEquals("other.jpg", store.find(2)!!.media.name)
        // A new file, for a From now on rule, whenever the file that had its id was first seen.
        assertEquals(100_100L, store.find(2)!!.firstSeenAt)
    }

    @Test
    fun followsFilesToNewIdsWhereTheIndexHasNoVersion() {
        // Below Android 10 a rebuilt index cannot be told from the old one: only a full listing shows it.
        sync(item(1), item(2), generations = false)
        store.setPick(listOf(1), Pick.NEVER)
        sync(
            item(2, generation = 1, name = "IMG_1.jpg"),
            item(3, generation = 2, name = "IMG_2.jpg"),
            item(1, generation = 3, name = "new.jpg", size = 300),
            generations = false,
            now = 100_000 + 24 * 3600 + 1,
        )
        assertEquals("IMG_1.jpg", store.find(2)!!.media.name)
        assertEquals(Pick.NEVER, store.find(2)!!.pick)
        assertEquals(BackupState.EXCLUDED, store.find(2)!!.state)
        assertEquals("IMG_2.jpg", store.find(3)!!.media.name)
        assertEquals(100_000L, store.find(3)!!.firstSeenAt)
        assertNull(store.find(1)!!.pick)
        assertEquals(100_000L + 24 * 3600 + 1, store.find(1)!!.firstSeenAt)
        assertEquals(BackupState.PENDING, store.find(1)!!.state)
    }

    /** More records than one batch: the merge of the index and the store must hold across the batches. */
    @Test
    fun aFullListingOfMoreThanOneBatchKeepsDropsAndAdds() {
        val first = (1L..1200L).map { item(it) }
        sync(*first.toTypedArray())
        store.setPick(listOf(1, 600, 1200), Pick.NEVER)
        val second = first.filter { it.mediaId !in setOf(3L, 501L, 1000L) } + item(1300)
        sync(*second.toTypedArray(), now = 100_000 + 24 * 3600 + 1)
        assertEquals(1198, store.records.size)
        assertNull(store.find(501))
        assertNotNull(store.find(1300))
        assertEquals(Pick.NEVER, store.find(600)!!.pick)
        assertEquals(100_000L, store.find(1200)!!.firstSeenAt)
    }

    @Test
    fun aPickStaysWithItsFile() {
        sync(item(1), item(2))
        store.setPick(listOf(1, 2), Pick.NEVER)
        // Edited in place: still that photo.
        sync(item(1, generation = 5, size = 200), item(2), now = 100_100)
        assertEquals(Pick.NEVER, store.find(1)!!.pick)
        // The index was rebuilt: the first file is under id 7 now, and id 2 is another file.
        sync(
            item(7, generation = 1, name = "IMG_1.jpg", size = 200),
            item(2, generation = 2, name = "other.jpg"),
            index = "v2",
            now = 100_200,
        )
        assertEquals(Pick.NEVER, store.find(7)!!.pick)
        assertEquals(BackupState.EXCLUDED, store.find(7)!!.state)
        assertNull(store.find(2)!!.pick)
        assertEquals(BackupState.PENDING, store.find(2)!!.state)
    }

    @Test
    fun aScanDoesNotUndoAPickMadeMeanwhile() {
        sync(item(1))
        val read = store.find(1)!!
        store.setPick(listOf(1), Pick.NEVER)
        store.saveScan(
            listOf(read.copy(media = read.media.copy(generation = 9))),
            emptyList(),
            store.scanPosition()!!,
            mapOf(1L to 1L),
        )
        assertEquals(Pick.NEVER, store.find(1)!!.pick)
        assertEquals(BackupState.EXCLUDED, store.find(1)!!.state)
    }

    @Test
    fun aPickMadeDuringAnIndexRebuildFollowsTheFile() {
        sync(item(1))
        val read = store.find(1)!!
        store.setPick(listOf(1), Pick.NEVER)
        // The rebuild scan read the file before the pick and found it under id 7.
        store.saveScan(
            listOf(read.copy(media = read.media.copy(mediaId = 7))),
            listOf(1L),
            ScanPosition("v2", 1, 0),
            mapOf(7L to 1L),
        )
        assertEquals(Pick.NEVER, store.find(7)!!.pick)
        assertEquals(BackupState.EXCLUDED, store.find(7)!!.state)
    }

    @Test
    fun withoutGenerationsListsWhatChangedByDateWithinADay() {
        sync(item(1, generation = 500), generations = false)
        assertEquals(
            500L,
            sync(item(1, generation = 500), item(2, generation = 600), generations = false, now = 100_100),
        )
        assertTrue(store.find(2) != null)
        assertEquals(0L, sync(item(1, generation = 500), generations = false, now = 100_000 + 24 * 3600 + 1))
    }

    @Test
    fun switchingToGenerationsListsEverythingOnce() {
        // An update to Android 11: the dates kept so far mean nothing as generations.
        sync(item(1, generation = 1_700_000_000), generations = false)
        assertEquals(0L, sync(item(1, generation = 3), now = 100_100))
    }

    private fun reader(vararg gone: Long) =
        object : MediaReader {
            override fun open(media: ScannedMedia) = throw java.io.IOException("not read here")

            override fun gone(items: List<ScannedMedia>) = items.map { it.mediaId }.filter { it in gone }.toSet()
        }

    /** Deleted for good while it waited: the index no longer lists it, and reading it would only fail. */
    @Test
    fun forgetsAWaitingItemTheDeviceNoLongerLists() {
        sync(item(1), item(2))
        MediaSync(store, "v1", true, 100_000).forgetGone(reader(2))
        assertNull(store.find(2))
        assertEquals(BackupState.PENDING, store.find(1)!!.state)
    }

    @Test
    fun forgetsNoItemThatIsAlreadyUnderWay() {
        sync(item(1), item(2))
        store.save(store.find(1)!!.copy(contentHash = "h", size = 100))
        store.save(store.find(2)!!.copy(sessionId = "s"))
        MediaSync(store, "v1", true, 100_000).forgetGone(reader(1, 2))
        assertNotNull(store.find(1))
        assertNotNull(store.find(2))
    }

    @Test
    fun forgetsNoItemTheUserPickedOrThatWasSentAlready() {
        sync(item(1), item(2))
        store.setPick(listOf(1L), Pick.ALWAYS)
        store.save(store.find(2)!!.copy(state = BackupState.UPLOADED))
        MediaSync(store, "v1", true, 100_000).forgetGone(reader(1, 2))
        assertNotNull(store.find(1))
        assertNotNull(store.find(2))
    }
}
