package com.lightcella.app.data

import android.content.ContentValues
import android.os.Environment
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.lightcella.app.LightcellaApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/** What a scan finds in the media index: on Android 11+ by generation, before by dates and full paths. */
@RunWith(RobolectricTestRunner::class)
class MediaScannerTest {
    private val app = ApplicationProvider.getApplicationContext<LightcellaApp>()
    private val index = Robolectric.setupContentProvider(FakeMediaStore::class.java, MediaStore.AUTHORITY)
    private val now = System.currentTimeMillis() / 1000

    private fun mount(
        primary: Boolean,
        uuid: String?,
        state: String = Environment.MEDIA_MOUNTED,
    ) = mountVolume(app, primary, uuid, state)

    private fun item(
        volume: String,
        id: Long,
        type: Int = MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE,
        name: String? = "IMG_$id.jpg",
        generation: Long = id,
        modified: Long = 1_700_000_000,
        added: Long = 1_700_000_000,
        taken: Long? = 1_699_999_999_000,
        path: String = "DCIM/Camera/",
        trashed: Boolean = false,
    ) = index.add(
        volume,
        ContentValues().apply {
            put("_id", id)
            put("_display_name", name)
            put("_size", 1000 + id)
            put("date_modified", modified)
            put("date_added", added)
            put("datetaken", taken)
            put("bucket_id", 7)
            put("bucket_display_name", "Camera")
            put("media_type", type)
            put("generation_modified", generation)
            put("relative_path", path)
            put("_data", path)
            put("is_trashed", if (trashed) 1 else 0)
        },
    )

    @Test
    fun aMediaStoreThatAnswersNothingIsNotTakenForAnEmptyOne() {
        mount(primary = true, uuid = null)
        item(MediaStore.VOLUME_EXTERNAL_PRIMARY, 1)
        index.unanswered = true
        assertThrows(IOException::class.java) { MediaScanner(app).scan(0) }
    }

    @Test
    fun theVolumesAreThePhonesAndItsSdCardsByMediaStoreName() {
        mount(primary = true, uuid = null)
        mount(primary = false, uuid = "1A2B-3C4D")
        mount(primary = false, uuid = "9F9F-0000", state = Environment.MEDIA_UNMOUNTED)
        assertEquals(setOf(MediaStore.VOLUME_EXTERNAL_PRIMARY, "1a2b-3c4d"), MediaScanner(app).mountedVolumes())
    }

    @Test
    fun photosAndVideosOfEveryVolumeAndNothingElse() {
        mount(primary = true, uuid = null)
        mount(primary = false, uuid = "1A2B-3C4D")
        item(MediaStore.VOLUME_EXTERNAL_PRIMARY, 1)
        item(MediaStore.VOLUME_EXTERNAL_PRIMARY, 2, type = MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO)
        item(MediaStore.VOLUME_EXTERNAL_PRIMARY, 3, type = MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO)
        item(MediaStore.VOLUME_EXTERNAL_PRIMARY, 4, type = MediaStore.Files.FileColumns.MEDIA_TYPE_NONE)
        item("1a2b-3c4d", 1, path = "Pictures/Trip/")
        val found = MediaScanner(app).scan(0)
        assertEquals(
            setOf(
                MediaStore.VOLUME_EXTERNAL_PRIMARY to 1L,
                MediaStore.VOLUME_EXTERNAL_PRIMARY to 2L,
                "1a2b-3c4d" to 1L,
            ),
            found.map { it.volume to it.mediaId }.toSet(),
        )
        assertEquals(3, found.size)
        val video = found.single { it.mediaId == 2L }
        assertTrue(video.video)
        assertEquals("IMG_2.jpg", video.name)
        assertEquals(1002L, video.scannedSize)
        assertEquals(7L, video.folderId)
        assertEquals("Camera", video.folderName)
        assertEquals("DCIM/Camera", video.folderPath)
        assertEquals(1_700_000_000L, video.mtimeSeconds)
        assertEquals("Pictures/Trip", found.single { it.volume == "1a2b-3c4d" }.folderPath)
    }

    @Test
    fun onlyWhatChangedAfterTheLastGeneration() {
        mount(primary = true, uuid = null)
        (1L..4L).forEach { item(MediaStore.VOLUME_EXTERNAL_PRIMARY, it, generation = it * 10) }
        val found = MediaScanner(app).scan(20)
        assertEquals(listOf(3L, 4L), found.map { it.mediaId })
        assertEquals(listOf(30L, 40L), found.map { it.generation })
    }

    @Test
    fun aPageIsTheFirstItemsAfterAnIdOfAllTheVolumesTogether() {
        mount(primary = true, uuid = null)
        mount(primary = false, uuid = "1A2B-3C4D")
        val phone = MediaStore.VOLUME_EXTERNAL_PRIMARY
        // Ids as MediaStore gives them: apart across volumes, and interleaved in time.
        listOf(1L, 2L, 5L, 6L, 9L, 10L, 11L).forEach { item(phone, it) }
        listOf(3L, 4L, 7L, 8L).forEach { item("1a2b-3c4d", it) }
        val scanner = MediaScanner(app)
        assertEquals((1L..5L).toList(), scanner.scanPage(0, 0, 5).map { it.mediaId })
        assertEquals(listOf(6L, 7L, 8L), scanner.scanPage(0, 5, 3).map { it.mediaId })
        assertEquals(listOf(phone, "1a2b-3c4d", "1a2b-3c4d"), scanner.scanPage(0, 5, 3).map { it.volume })
        assertEquals(listOf(11L), scanner.scanPage(0, 10, 5).map { it.mediaId })
        assertEquals(emptyList<Long>(), scanner.scanPage(0, 11, 5).map { it.mediaId })
        // Walked a page at a time, every item once and in order.
        val walked = mutableListOf<Long>()
        while (true) {
            val page = scanner.scanPage(0, walked.lastOrNull() ?: 0, 3)
            if (page.isEmpty()) break
            assertTrue(page.size <= 3)
            walked += page.map { it.mediaId }
        }
        assertEquals((1L..11L).toList(), walked)
    }

    @Test
    fun aPageOnlyHasWhatChangedSince() {
        mount(primary = true, uuid = null)
        (1L..6L).forEach { item(MediaStore.VOLUME_EXTERNAL_PRIMARY, it, generation = it * 10) }
        assertEquals(listOf(4L, 5L), MediaScanner(app).scanPage(30, 3, 2).map { it.mediaId })
    }

    @Test
    fun scanningWalksSeveralPagesOfSeveralVolumes() {
        mount(primary = true, uuid = null)
        mount(primary = false, uuid = "1A2B-3C4D")
        // More than the pages of a scan hold; ids alternate between the volumes.
        (1L..2300L).forEach { item(if (it % 2 == 0L) MediaStore.VOLUME_EXTERNAL_PRIMARY else "1a2b-3c4d", it) }
        val found = MediaScanner(app).scan(0)
        assertEquals((1L..2300L).toList(), found.map { it.mediaId })
    }

    @Test
    fun aPageOfRowsLeftOutIsNotTheEndOfTheIndex() {
        mount(primary = true, uuid = null)
        // More nameless rows than a page holds, then photos.
        (1L..2500L).forEach { item(MediaStore.VOLUME_EXTERNAL_PRIMARY, it, name = null) }
        (2501L..2503L).forEach { item(MediaStore.VOLUME_EXTERNAL_PRIMARY, it) }
        val scanner = MediaScanner(app)
        assertEquals(listOf(2501L, 2502L, 2503L), scanner.scanPage(0, 0, 1000).map { it.mediaId })
        assertEquals(listOf(2501L, 2502L, 2503L), scanner.scan(0).map { it.mediaId })
    }

    @Test
    fun aPageListsOnlyTheVolumesItIsGiven() {
        mount(primary = true, uuid = null)
        mount(primary = false, uuid = "1A2B-3C4D")
        item(MediaStore.VOLUME_EXTERNAL_PRIMARY, 1)
        item("1a2b-3c4d", 2)
        val scanner = MediaScanner(app)
        assertEquals(listOf(1L, 2L), scanner.scanPage(0, 0, 10).map { it.mediaId })
        assertEquals(
            listOf(1L),
            scanner.scanPage(0, 0, 10, setOf(MediaStore.VOLUME_EXTERNAL_PRIMARY)).map { it.mediaId },
        )
    }

    @Test
    fun aVolumeThatWentAwayBeforeItsGenerationWasReadIsAFailedListing() {
        mount(primary = true, uuid = null)
        item(MediaStore.VOLUME_EXTERNAL_PRIMARY, 1)
        index.generationFailure = IllegalArgumentException("Volume not found")
        assertThrows(IOException::class.java) { MediaScanner(app).sync(BackupDatabase(app), now) }
    }

    @Test
    fun whenItWasTakenOrElseAdded() {
        mount(primary = true, uuid = null)
        item(MediaStore.VOLUME_EXTERNAL_PRIMARY, 1, taken = 1_600_000_000_123)
        item(MediaStore.VOLUME_EXTERNAL_PRIMARY, 2, taken = null, added = 1_650_000_000)
        item(MediaStore.VOLUME_EXTERNAL_PRIMARY, 3, taken = 0, added = 1_650_000_001)
        val taken = MediaScanner(app).scan(0).associate { it.mediaId to it.takenMillis }
        assertEquals(mapOf(1L to 1_600_000_000_123L, 2L to 1_650_000_000_000L, 3L to 1_650_000_001_000L), taken)
    }

    @Test
    fun anItemTheIndexNoLongerListsIsGoneUnlessItsVolumeIsNotMounted() {
        mount(primary = true, uuid = null)
        item(MediaStore.VOLUME_EXTERNAL_PRIMARY, 1)
        val listed = MediaScanner(app).scan(0).single()
        val missing = listed.copy(mediaId = 9)
        val onAnSdCardThatIsOut = listed.copy(mediaId = 8, volume = "1a2b-3c4d")
        assertEquals(setOf(9L), MediaScanner(app).gone(listOf(listed, missing, onAnSdCardThatIsOut)))
    }

    @Test
    fun anIndexThatCannotBeReadSaysNothingIsGone() {
        mount(primary = true, uuid = null)
        item(MediaStore.VOLUME_EXTERNAL_PRIMARY, 1)
        val missing = MediaScanner(app).scan(0).single().copy(mediaId = 9)
        index.failure = IllegalArgumentException("volume went away")
        assertEquals(emptySet<Long>(), MediaScanner(app).gone(listOf(missing)))
    }

    @Test
    fun trashedItemsAreListedAsTrashedAndNamelessOnesNot() {
        mount(primary = true, uuid = null)
        item(MediaStore.VOLUME_EXTERNAL_PRIMARY, 1, trashed = true)
        item(MediaStore.VOLUME_EXTERNAL_PRIMARY, 2)
        item(MediaStore.VOLUME_EXTERNAL_PRIMARY, 3, name = null)
        val found = MediaScanner(app).scan(0)
        assertEquals(listOf(1L, 2L), found.map { it.mediaId })
        assertTrue(found[0].trashed)
        assertFalse(found[1].trashed)
    }

    @Test
    @Config(sdk = [28])
    fun belowAndroid10TheVolumesAreThePhoneAndItsSdCardsByUuid() {
        mount(primary = true, uuid = null)
        mount(primary = false, uuid = "1A2B-3C4D")
        assertEquals(setOf(MediaScanner.LEGACY_VOLUME, "1a2b-3c4d"), MediaScanner(app).mountedVolumes())
    }

    @Test
    @Config(sdk = [28])
    fun belowAndroid10TheFullPathTellsTheVolumeAndTheFolder() {
        val volume = MediaScanner.LEGACY_VOLUME
        item(volume, 1, path = "/storage/emulated/0/DCIM/Camera/IMG_1.jpg")
        item(volume, 2, path = "/storage/1A2B-3C4D/Pictures/Trip/IMG_2.jpg")
        val found = MediaScanner(app).scan(0)
        assertEquals(
            listOf("external" to "DCIM/Camera", "1a2b-3c4d" to "Pictures/Trip"),
            found.map {
                it.volume to
                    it.folderPath
            },
        )
        assertFalse(found[0].trashed)
    }

    @Test
    @Config(sdk = [28])
    fun belowAndroid10AnSdCardItemIsAskedAboutInTheOneIndexAndAnUnmountedCardIsKept() {
        mount(primary = true, uuid = null)
        mount(primary = false, uuid = "1A2B-3C4D")
        item(MediaScanner.LEGACY_VOLUME, 1, path = "/storage/1A2B-3C4D/Pictures/Trip/IMG_1.jpg")
        val onTheCard = MediaScanner(app).scan(0).single()
        assertEquals(emptySet<Long>(), MediaScanner(app).gone(listOf(onTheCard)))
        assertEquals(setOf(9L), MediaScanner(app).gone(listOf(onTheCard, onTheCard.copy(mediaId = 9))))
        val onAnotherCard = onTheCard.copy(mediaId = 8, volume = "5e6f-7a8b")
        assertEquals(emptySet<Long>(), MediaScanner(app).gone(listOf(onAnotherCard)))
    }

    @Test
    @Config(sdk = [28])
    fun belowAndroid11WhatChangedIsFoundByItsDates() {
        val volume = MediaScanner.LEGACY_VOLUME
        val last = 1_700_000_000L
        item(volume, 1, modified = last - 1, added = last - 1)
        // Written later in the second of the last listing.
        item(volume, 2, modified = last, added = last - 100)
        // Copied in with its old modification date.
        item(volume, 3, modified = last - 1000, added = last + 5)
        item(volume, 4, modified = last + 10, added = last + 10)
        val found = MediaScanner(app).scan(last)
        assertEquals(listOf(2L, 3L, 4L), found.map { it.mediaId })
        assertEquals(listOf(last, last - 1000, last + 10), found.map { it.generation })
    }

    @Test
    @Config(sdk = [28])
    fun aDateAheadOfTheClockCountsAsNow() {
        item(MediaScanner.LEGACY_VOLUME, 1, modified = now + 86_400)
        val generation = MediaScanner(app).scan(0).single().generation
        assertTrue(generation in now..now + 5)
    }
}
