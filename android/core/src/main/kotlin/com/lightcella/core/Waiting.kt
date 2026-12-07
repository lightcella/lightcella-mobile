package com.lightcella.core

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * How long an item waits after it arrived before it is backed up, so that a photo taken by mistake can be deleted.
 * Times are in seconds since the epoch.
 */
class Waiting(
    wait: Long,
    /**
     * What arrived up to this time does not wait: the user asked to back up now. Photos taken after that still do, even
     * in the same folder and while the run goes.
     */
    private val sentAnyway: Long = 0,
) {
    /** What the user asked for, but never less than [MIN_SECONDS]: a photo still being written must not be sent. */
    val seconds = maxOf(wait, MIN_SECONDS)

    /** What arrived up to this time has waited long enough at [now]. */
    fun readyAt(now: Long) = maxOf(sentAnyway, now - seconds)

    /** When what was last modified at [mtime] has waited long enough. */
    fun readyOf(mtime: Long) = mtime + seconds

    /**
     * When the first of what [store] has waiting, and that has not waited enough at [now], has; null when all of it
     * has, or nothing waits. Never zero: that one has waited enough.
     */
    fun ripeningIn(
        store: BackupStore,
        now: Long,
    ): Duration? = store.firstToRipen(readyAt(now))?.let { maxOf(readyOf(it) - now, 0L).seconds }

    /**
     * When the next run is due for what [store] has waiting at [now]: at once if something became ready since a run
     * that took what arrived up to [lastReadyAt] (what that run left over is for the hourly retry, not for this); else
     * when the first still waiting is ready ([ripeningIn]); null when nothing is.
     */
    fun wakeIn(
        store: BackupStore,
        now: Long,
        lastReadyAt: Long,
    ): Duration? {
        val readyAt = readyAt(now)
        val fresh = store.countReady(readyAt) - store.countReady(minOf(lastReadyAt, readyAt))
        return if (fresh > 0) Duration.ZERO else ripeningIn(store, now)
    }

    companion object {
        const val MIN_SECONDS = 5L

        /** The same for everyone: long enough to delete a photo that should not leave the phone. */
        const val DEFAULT_SECONDS = 15 * 60L
    }
}
