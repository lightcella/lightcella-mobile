package com.lightcella.core

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** How a backup run ended, for [Scheduling]. */
enum class RunOutcome {
    /** Nothing left to send now. */
    DONE,

    /** Files are waiting: try again in an hour. */
    RETRY_LATER,

    /** Stopped by the system: the platform's own retry applies. */
    STOPPED,

    /** Another run held the files for over a minute. */
    BUSY,

    /** Waiting for the user (paused, disconnected, a problem only they can fix); a run would only meet the same answer. */
    NEEDS_USER,
}

/**
 * What the platform does with its queue of runs. [runIn] is when the one run to queue is due, null for none;
 * [retryDueAt] is the retry owed from now on, in seconds since the epoch (0 when none), to be stored for the next plan,
 * or null to leave what is stored;
 * [cancel] drops the run queued.
 */
data class Plan(
    val runIn: Duration?,
    val retryDueAt: Long?,
    val cancel: Boolean = false,
)

/**
 * When the next backup run is due, decided from the store alone, so every platform queues its runs the same way. The
 * platform applies the [Plan], and tells this what only it knows: whether it is paused, and which problems keep a run
 * queued.
 *
 * Times are in seconds since the epoch.
 */
class Scheduling(
    private val store: BackupStore,
    private val waiting: Waiting,
    /** The time up to which the last run took what was modified: what ripened since is not left over, but new. */
    private val lastRunReadyAt: Long,
    /** When the last run began: a photo first seen after it is new, whatever its date. */
    private val lastRunAt: Long,
) {
    /**
     * After a run that ended with [outcome]: the retry that outcome owes, and the run for the sooner of it and the first
     * photo still waiting. Nothing for an outcome that stops here, and none while [paused].
     */
    fun afterRun(
        outcome: RunOutcome,
        now: Long,
        paused: Boolean,
    ): Plan {
        val retryDueAt = retryDueAt(outcome, now, paused)
        val goesOn = !paused && (retryDueAt > 0 || outcome == RunOutcome.DONE)
        return Plan(if (goesOn) wakeIn(now, retryDueAt) else null, retryDueAt)
    }

    /**
     * For what the store has waiting, when something changed or the app starts, with [retryDueAt] owed from before.
     * With [keep] a run already queued stays: files left over with no retry owed (a run lost to a stop) get the hourly one.
     * Without it the queue is set again, and cancelled when nothing is waiting and the platform has no [reason] to keep a
     * run.
     */
    fun now(
        now: Long,
        retryDueAt: Long,
        keep: Boolean,
        reason: Boolean,
    ): Plan {
        wakeIn(now, retryDueAt)?.let { return Plan(it, null) }
        return when {
            !keep -> Plan(null, null, cancel = nothingToDo(reason))
            store.pending(waiting.readyAt(now)).ready > 0 -> Plan(RETRY, now + RETRY.inWholeSeconds)
            else -> Plan(null, null)
        }
    }

    /** Whether a queued run has nothing left to send: no photo waits, and the platform has no [reason] to keep one. */
    fun nothingToDo(reason: Boolean) = !reason && store.count(BackupState.PENDING) == 0

    private fun wakeIn(
        now: Long,
        retryDueAt: Long,
    ) = waiting.wakeIn(store, now, lastRunReadyAt, lastRunAt, retryDueAt)

    companion object {
        /** How long after a run the files it could not send are tried again. */
        val RETRY = 60.minutes

        /** When the files a run that ended with [outcome] at [now] leaves are tried again; 0 when none are owed. */
        fun retryDueAt(
            outcome: RunOutcome,
            now: Long,
            paused: Boolean,
        ) = if (paused) 0 else retryIn(outcome)?.let { now + it.inWholeSeconds } ?: 0

        /** How long after a run that ended with [outcome] the files it left are tried again; null when none are owed. */
        fun retryIn(outcome: RunOutcome): Duration? =
            when (outcome) {
                // Busy: another run holds the files; look again in a while.
                RunOutcome.BUSY -> 15.minutes

                RunOutcome.RETRY_LATER -> RETRY

                else -> null
            }
    }
}
