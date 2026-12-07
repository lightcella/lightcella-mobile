package com.lightcella.core

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class WaitingTest {
    private val store = MemoryStore()
    private val waiting = Waiting(100)

    private fun pending(
        id: Long,
        mtime: Long,
        seen: Long = mtime,
    ) {
        val media = ScannedMedia(id, "external_primary", 1, "Camera", false, "IMG_$id.jpg", mtime, id, id, 10)
        store.records[id] = BackupRecord(media, firstSeenAt = seen)
    }

    @Test
    fun aReadyPhotoFirstSeenAfterTheLastRunWakesAtOnceWhateverItsDate() {
        // Copied in with an old date after the run: nothing ripens, yet it is new.
        pending(1, mtime = 100, seen = 990)
        assertEquals(Duration.ZERO, waiting.wakeIn(store, now = 1000, lastReadyAt = 900, lastRunAt = 950))
    }

    @Test
    fun aReadyPhotoFirstSeenBeforeTheLastRunIsLeftOverNotNew() {
        pending(1, mtime = 100, seen = 940)
        assertEquals(null, waiting.wakeIn(store, now = 1000, lastReadyAt = 900, lastRunAt = 950))
    }

    @Test
    fun noWakeWhenNothingIsPending() {
        assertEquals(null, waiting.wakeIn(store, now = 1000, lastReadyAt = 0))
    }

    @Test
    fun noEarlyWakeWhenOnlyPhotosThatMustStillWaitArePending() {
        pending(1, mtime = 950)
        pending(2, mtime = 990)
        // The older one has waited 50 of its 100 seconds.
        assertEquals(50.seconds, waiting.wakeIn(store, now = 1000, lastReadyAt = 0))
    }

    @Test
    fun aPhotoThatHasWaitedEnoughWakesAtOnceWhateverTheOthersAre() {
        pending(1, mtime = 900)
        pending(2, mtime = 990)
        assertEquals(Duration.ZERO, waiting.wakeIn(store, now = 1000, lastReadyAt = 0))
    }

    @Test
    fun whatIsNotPendingDoesNotWake() {
        pending(1, mtime = 990)
        store.records[1] = store.records[1]!!.copy(state = BackupState.UPLOADED)
        assertEquals(null, waiting.wakeIn(store, now = 1000, lastReadyAt = 0))
    }

    @Test
    fun theFiveSecondMinimumHoldsWhenTheWaitIsOff() {
        pending(1, mtime = 998)
        assertEquals(3.seconds, Waiting(0).wakeIn(store, now = 1000, lastReadyAt = 0))
        assertEquals(Waiting.MIN_SECONDS, Waiting(0).seconds)
    }

    @Test
    fun aPhotoAlreadyHashedIsALeftoverNotNewWork() {
        pending(1, mtime = 999)
        store.records[1] = store.records[1]!!.copy(contentHash = "h", size = 10)
        assertEquals(null, waiting.wakeIn(store, now = 1000, lastReadyAt = 0))
    }

    @Test
    fun whatWasModifiedBeforeBackUpNowDoesNotWaitButWhatComesAfterDoes() {
        val forced = Waiting(100, sentAnyway = 990)
        pending(1, mtime = 985)
        assertEquals(Duration.ZERO, forced.wakeIn(store, now = 1000, lastReadyAt = 0))
        store.records[1] = store.records[1]!!.copy(state = BackupState.UPLOADED)
        pending(2, mtime = 991)
        assertEquals(91.seconds, forced.wakeIn(store, now = 1000, lastReadyAt = 0))
    }

    @Test
    fun aLeftoverDoesNotWakeButAPhotoStillWaitingDoes() {
        pending(1, mtime = 900)
        assertEquals(null, waiting.wakeIn(store, now = 1000, lastReadyAt = 900))
        pending(2, mtime = 950)
        assertEquals(50.seconds, waiting.wakeIn(store, now = 1000, lastReadyAt = 900))
    }

    @Test
    fun backUpNowSendsAPhotoDatedAheadOfTheClockToo() {
        val forced = Waiting(100, sentAnyway = 990)
        // First seen at 980, dated for later: not what comes after the tap.
        store.records[1] =
            BackupRecord(
                ScannedMedia(1, "external_primary", 1, "Camera", false, "IMG_1.jpg", 5000, 1, 1, 10),
                firstSeenAt = 980,
            )
        assertEquals(Duration.ZERO, forced.wakeIn(store, now = 1000, lastReadyAt = 0))
    }

    @Test
    fun theWakeIsTheSoonerOfTheRetryOwedAndTheFirstPhotoToRipen() {
        pending(1, mtime = 950)
        assertEquals(50.seconds, waiting.wakeIn(store, now = 1000, lastReadyAt = 0, retryDueAt = 4600))
        assertEquals(30.seconds, waiting.wakeIn(store, now = 1000, lastReadyAt = 0, retryDueAt = 1030))
    }

    @Test
    fun aRetryOwedWakesWhenNothingIsWaitingAndAtOnceWhenItIsOverdue() {
        assertEquals(3600.seconds, waiting.wakeIn(store, now = 1000, lastReadyAt = 0, retryDueAt = 4600))
        assertEquals(Duration.ZERO, waiting.wakeIn(store, now = 1000, lastReadyAt = 0, retryDueAt = 900))
        assertEquals(null, waiting.wakeIn(store, now = 1000, lastReadyAt = 0, retryDueAt = 0))
    }

    @Test
    fun theBoundaryIsExact() {
        pending(1, mtime = 900)
        assertEquals(Duration.ZERO, waiting.wakeIn(store, now = 1000, lastReadyAt = 0))
        assertEquals(1.seconds, waiting.wakeIn(store, now = 999, lastReadyAt = 0))
    }

    @Test
    fun whatARunLeftOverIsNotNewButWhatBecameReadySinceIs() {
        pending(1, mtime = 800)
        // The last run took what was modified up to 850; the photo was ready then and was left.
        assertEquals(null, waiting.wakeIn(store, now = 1000, lastReadyAt = 850))
        pending(2, mtime = 920)
        assertEquals(Duration.ZERO, waiting.wakeIn(store, now = 1020, lastReadyAt = 850))
    }

    @Test
    fun aLeftoverDoesNotHideAPhotoThatMustStillWait() {
        pending(1, mtime = 800)
        pending(2, mtime = 990)
        assertEquals(90.seconds, waiting.wakeIn(store, now = 1000, lastReadyAt = 850))
    }
}
