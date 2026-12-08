package com.lightcella.core

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * The minimum battery level a run needs, which WorkManager has no constraint for: a run that finds the battery under it
 * is queued for the charger instead, the one thing the platform can wait for that raises it.
 */
object Battery {
    /**
     * The ends of the setting. At [LOWEST] there is no minimum of the user's (Android's own "battery not low" still
     * holds runs back near 15 %): the lowest real one is the step above it.
     */
    const val LOWEST = 15
    const val HIGHEST = 90

    /** How often a run waiting for the charger has the level read again, and how long one queued again for it waits. */
    val RECHECK = 30.minutes

    /** Whether a phone at [level] percent (-1 when unknown), [charging] or not, is too low for a run with [minimum]. */
    fun holdsBack(
        level: Int,
        charging: Boolean,
        minimum: Int,
    ) = minimum > 0 && !charging && level in 0 until minimum

    /**
     * How long the run queued for the charger waits, after one that found the battery under the minimum. [forCharger]
     * when that one was itself queued for the charger: the platform then called the phone charging where the battery
     * did not (a charge limit under the minimum, a port too weak to charge), and would start the next at once, over
     * and over.
     */
    fun chargerRunIn(forCharger: Boolean): Duration = if (forCharger) RECHECK else Duration.ZERO

    /** Where the run queued for the charger stands. */
    enum class ChargerRun {
        NONE,

        /** Queued behind a run still going: replacing it would stop that one. */
        BEHIND_RUN,

        QUEUED,
    }

    /** What a reading of the level does with the run waiting for the charger. */
    sealed interface Recheck {
        /** Nothing waits for the charger any more: no more readings. */
        data object Stop : Recheck

        /** Read the level again in [RECHECK]. */
        data object Again : Recheck

        /** Queue the run again without the charger, due in [runIn], the time it had. */
        data class Release(
            val runIn: Duration,
        ) : Recheck
    }

    /**
     * A reading of the level while [run] waits for the charger, due at [runAt] (seconds since the epoch, as [now]):
     * nothing else says when the level rose without it (charged where the run could not go, then unplugged). [holdsBack]
     * is what [holdsBack] says of the battery now.
     */
    fun recheck(
        run: ChargerRun,
        runAt: Long,
        now: Long,
        holdsBack: Boolean,
        paused: Boolean,
    ): Recheck =
        when {
            paused || run == ChargerRun.NONE -> Recheck.Stop
            run == ChargerRun.BEHIND_RUN || holdsBack -> Recheck.Again
            else -> Recheck.Release((runAt - now).coerceAtLeast(0).seconds)
        }
}
