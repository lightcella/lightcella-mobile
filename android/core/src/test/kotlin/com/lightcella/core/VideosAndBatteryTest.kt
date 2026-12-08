package com.lightcella.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideosAndBatteryTest {
    private fun media(
        id: Long,
        video: Boolean,
    ) = ScannedMedia(id, "external_primary", 1, "Camera", video, "F_$id", 1000, id * 1000, id, 100)

    private fun record(
        id: Long,
        video: Boolean,
        pick: Pick? = null,
    ) = BackupRecord(media(id, video), firstSeenAt = 1, pick = pick)

    @Test
    fun noVideosLeavesVideosOutAndKeepsPhotos() {
        assertEquals(BackupState.EXCLUDED, record(1, true).ruledBy(FolderRule.Everything, videos = false).state)
        assertEquals(BackupState.PENDING, record(2, false).ruledBy(FolderRule.Everything, videos = false).state)
        assertEquals(BackupState.PENDING, record(1, true).ruledBy(FolderRule.Everything, videos = true).state)
    }

    @Test
    fun aVideoPickedByHandIsSentAnyway() {
        assertEquals(BackupState.PENDING, record(1, true, Pick.ALWAYS).ruledBy(FolderRule.Off, videos = false).state)
    }

    @Test
    fun turningVideosBackOnQueuesThemAgain() {
        val store = MemoryStore()
        store.saveRule(null, FolderRule.Everything)
        store.saveScan(
            listOf(record(1, true), record(2, false)),
            emptyList(),
            ScanPosition("v", 1, 0),
            emptyMap(),
        )
        store.setVideos(false)
        assertEquals(BackupState.EXCLUDED, store.find(1)!!.state)
        assertEquals(BackupState.PENDING, store.find(2)!!.state)
        store.setVideos(true)
        assertEquals(BackupState.PENDING, store.find(1)!!.state)
    }

    @Test
    fun aSentVideoStaysSentWhenVideosAreTurnedOff() {
        val store = MemoryStore()
        store.saveRule(null, FolderRule.Everything)
        store.saveScan(listOf(record(1, true)), emptyList(), ScanPosition("v", 1, 0), emptyMap())
        store.save(store.find(1)!!.copy(state = BackupState.UPLOADED))
        store.setVideos(false)
        assertEquals(BackupState.UPLOADED, store.find(1)!!.state)
    }

    @Test
    fun theBatteryIsUnderTheMinimumOnlyBelowItAndNotWhileCharging() {
        assertEquals(Battery.Band.UNDER, Battery.band(29, charging = false, minimum = 30))
        assertEquals(Battery.Band.OVER, Battery.band(30 + Battery.MARGIN, charging = false, minimum = 30))
        assertEquals(Battery.Band.OVER, Battery.band(10, charging = true, minimum = 30))
        assertEquals(Battery.Band.OVER, Battery.band(10, charging = false, minimum = 0))
        assertEquals(Battery.Band.OVER, Battery.band(-1, charging = false, minimum = 30))
    }

    /** A level that comes back by a point or two once a run stops must not start it again. */
    @Test
    fun aRunWaitingForTheChargerGoesWithoutItOnlyWellOverTheMinimum() {
        fun band(
            level: Int,
            minimum: Int = 30,
        ) = Battery.band(level, charging = false, minimum = minimum)
        assertEquals(Battery.Band.UNDER, band(29))
        assertEquals(Battery.Band.WITHIN, band(30))
        assertEquals(Battery.Band.WITHIN, band(30 + Battery.MARGIN - 1))
        assertEquals(Battery.Band.OVER, band(30 + Battery.MARGIN))
        // The highest minimum still lets a run go short of a full battery.
        assertEquals(Battery.Band.WITHIN, band(Battery.HIGHEST, Battery.HIGHEST))
        assertEquals(Battery.Band.OVER, band(Battery.HIGHEST + Battery.MARGIN, Battery.HIGHEST))
        assertEquals(Battery.Band.OVER, Battery.band(30, charging = true, minimum = 30))
    }
}
