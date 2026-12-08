package com.lightcella.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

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
    fun theBatteryHoldsARunBackOnlyBelowTheMinimumAndNotWhileCharging() {
        assertTrue(Battery.holdsBack(29, charging = false, minimum = 30))
        assertFalse(Battery.holdsBack(30, charging = false, minimum = 30))
        assertFalse(Battery.holdsBack(10, charging = true, minimum = 30))
        assertFalse(Battery.holdsBack(10, charging = false, minimum = 0))
        assertFalse(Battery.holdsBack(-1, charging = false, minimum = 30))
    }

    /** The platform may call the phone charging where the battery does not: the run it starts must not loop. */
    @Test
    fun aRunQueuedForTheChargerThatFindsTheBatteryLowWaitsBeforeTheNext() {
        assertEquals(Duration.ZERO, Battery.chargerRunIn(forCharger = false))
        assertEquals(Battery.RECHECK, Battery.chargerRunIn(forCharger = true))
    }

    @Test
    fun aRecheckReleasesTheRunOnlyWhenTheBatteryNoLongerHoldsItBack() {
        fun recheck(
            run: Battery.ChargerRun,
            holdsBack: Boolean,
            paused: Boolean = false,
        ) = Battery.recheck(run, runAt = 1_000 + 3_600, now = 1_000, holdsBack, paused)

        assertEquals(Battery.Recheck.Release(60.minutes), recheck(Battery.ChargerRun.QUEUED, holdsBack = false))
        assertEquals(Battery.Recheck.Again, recheck(Battery.ChargerRun.QUEUED, holdsBack = true))
        // Behind a run going on, replacing it would stop that one.
        assertEquals(Battery.Recheck.Again, recheck(Battery.ChargerRun.BEHIND_RUN, holdsBack = false))
        assertEquals(Battery.Recheck.Stop, recheck(Battery.ChargerRun.NONE, holdsBack = false))
        assertEquals(Battery.Recheck.Stop, recheck(Battery.ChargerRun.QUEUED, holdsBack = false, paused = true))
    }

    @Test
    fun aRunReleasedPastItsTimeGoesAtOnce() {
        assertEquals(
            Battery.Recheck.Release(Duration.ZERO),
            Battery.recheck(Battery.ChargerRun.QUEUED, runAt = 900, now = 1_000, holdsBack = false, paused = false),
        )
    }
}
