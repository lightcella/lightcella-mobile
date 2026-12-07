package com.lightcella.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class SchedulingTest {
    private val store = MemoryStore()
    private val now = 10_000L

    private fun scheduling(lastRunReadyAt: Long = 0) =
        Scheduling(store, Waiting(100), lastRunReadyAt, lastRunAt = Long.MAX_VALUE)

    private fun pending(
        id: Long,
        mtime: Long,
    ) {
        val media = ScannedMedia(id, "external_primary", 1, "Camera", false, "IMG_$id.jpg", mtime, id, id, 10)
        store.records[id] = BackupRecord(media, firstSeenAt = mtime)
    }

    @Test
    fun theRetryEachOutcomeOwes() {
        assertEquals(15.minutes, Scheduling.retryIn(RunOutcome.BUSY))
        assertEquals(60.minutes, Scheduling.retryIn(RunOutcome.RETRY_LATER))
        assertEquals(null, Scheduling.retryIn(RunOutcome.DONE))
        assertEquals(null, Scheduling.retryIn(RunOutcome.STOPPED))
        assertEquals(null, Scheduling.retryIn(RunOutcome.NEEDS_USER))
    }

    @Test
    fun afterAFinishedRunTheNextOneIsForTheFirstPhotoToRipen() {
        pending(1, mtime = now - 40)
        assertEquals(Plan(60.seconds, 0), scheduling(now - 100).afterRun(RunOutcome.DONE, now, paused = false))
    }

    @Test
    fun afterAFinishedRunWithNothingWaitingNothingIsQueued() {
        assertEquals(Plan(null, 0), scheduling().afterRun(RunOutcome.DONE, now, paused = false))
    }

    @Test
    fun filesLeftOverAreRetriedInAnHourAndTheRetryIsKept() {
        pending(1, mtime = now - 500)
        val plan = scheduling(now - 100).afterRun(RunOutcome.RETRY_LATER, now, paused = false)
        assertEquals(Plan(60.minutes, now + 3600), plan)
    }

    @Test
    fun aPhotoThatRipensBeforeTheRetryComesFirst() {
        pending(1, mtime = now - 40)
        val plan = scheduling(now - 100).afterRun(RunOutcome.RETRY_LATER, now, paused = false)
        assertEquals(Plan(60.seconds, now + 3600), plan)
    }

    @Test
    fun aPhotoThatRippenedDuringTheRunIsSentAtOnce() {
        pending(1, mtime = now - 150)
        val plan = scheduling(lastRunReadyAt = now - 200).afterRun(RunOutcome.RETRY_LATER, now, paused = false)
        assertEquals(Plan(Duration.ZERO, now + 3600), plan)
    }

    @Test
    fun anOutcomeThatNeedsTheUserOrWasStoppedQueuesNothingAndOwesNothing() {
        pending(1, mtime = now - 500)
        for (outcome in listOf(RunOutcome.NEEDS_USER, RunOutcome.STOPPED)) {
            assertEquals(Plan(null, 0), scheduling().afterRun(outcome, now, paused = false))
        }
    }

    @Test
    fun nothingIsQueuedWhilePaused() {
        pending(1, mtime = now - 500)
        assertEquals(Plan(null, 0), scheduling().afterRun(RunOutcome.RETRY_LATER, now, paused = true))
    }

    @Test
    fun aQueueSetAgainIsForTheFirstPhotoToRipenAndKeepsTheRetryOwed() {
        pending(1, mtime = now - 40)
        assertEquals(Plan(60.seconds, null), scheduling().now(now, now + 99, keep = false, reason = false))
    }

    @Test
    fun aQueueSetAgainWithNothingWaitingIsCancelledUnlessAReasonKeepsIt() {
        assertTrue(scheduling().now(now, 0, keep = false, reason = false).cancel)
        assertFalse(scheduling().now(now, 0, keep = false, reason = true).cancel)
        pending(1, mtime = now)
        assertFalse(scheduling().nothingToDo(reason = false))
    }

    @Test
    fun aQueuedRunThatStaysGetsTheHourlyRetryOnlyForFilesLeftOverWithNoneOwed() {
        pending(1, mtime = now - 500)
        // Ripened before the last run: left over, not new.
        val left = scheduling(lastRunReadyAt = now).now(now, 0, keep = true, reason = false)
        assertEquals(Plan(60.minutes, now + 3600), left)
        store.records.clear()
        assertEquals(Plan(null, null), scheduling().now(now, 0, keep = true, reason = false))
    }
}
