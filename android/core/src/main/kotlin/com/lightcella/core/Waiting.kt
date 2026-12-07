package com.lightcella.core

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * How long an item waits after it was last modified before it is backed up, so that a photo taken by mistake can be deleted.
 * Times are in seconds since the epoch.
 */
class Waiting(
    wait: Long,
    /**
     * What was modified up to this time does not wait: the user asked to back up now. Photos taken after that still do, even
     * in the same folder and while the run goes.
     */
    private val sentAnyway: Long = 0,
) {
    /** What the user asked for, but never less than [MIN_SECONDS]: a photo still being written must not be sent. */
    val seconds = maxOf(wait, MIN_SECONDS)

    /** What was modified up to this time has waited long enough at [now]. */
    fun readyAt(now: Long) = maxOf(sentAnyway, now - seconds)

    /** When what was last modified at [mtime] has waited long enough. */
    fun readyOf(mtime: Long) = mtime + seconds

    /**
     * When the next run is due at [now]: the sooner of two things. At once if something became ready since a run that
     * took what was modified up to [lastReadyAt] (what that run left over is for the retry, not for this), or a scan saw a
     * photo after that run began at [lastRunAt] (new, whatever its date), else when the first photo still waiting is ready; and the retry owed at [retryDueAt] (0 when none). Null when neither is.
     */
    fun wakeIn(
        store: BackupStore,
        now: Long,
        lastReadyAt: Long,
        lastRunAt: Long = Long.MAX_VALUE,
        retryDueAt: Long = 0,
    ): Duration? {
        val readyAt = readyAt(now)
        val ripening =
            store.pending(minOf(lastReadyAt, readyAt), lastRunAt).firstToRipen?.let {
                if (it <= readyAt) Duration.ZERO else (readyOf(it) - now).seconds
            }
        val retry = retryDueAt.takeIf { it > 0 }?.let { maxOf(it - now, 0L).seconds }
        return listOfNotNull(ripening, retry).minOrNull()
    }

    companion object {
        const val MIN_SECONDS = 5L

        /** The same for everyone: long enough to delete a photo that should not leave the phone. */
        const val DEFAULT_SECONDS = 15 * 60L
    }
}
