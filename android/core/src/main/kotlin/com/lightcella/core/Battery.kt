package com.lightcella.core

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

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

    /**
     * How far over the minimum the level must be before a run that waits for the charger goes without it, so that a
     * level coming back by a point or two once a run stops does not start it again. 0 until the band is turned on.
     */
    const val MARGIN = 0

    /** Where the battery stands against the user's minimum. */
    enum class Band {
        /** Under the minimum, not charging: no run starts, and one going stops. */
        UNDER,

        /** From the minimum to under the minimum and [MARGIN], not charging: what goes goes on, what waits waits. */
        WITHIN,

        /** At or over the minimum and [MARGIN], or charging, or no minimum, or no level known. */
        OVER,
    }

    /** The band a phone at [level] percent (-1 when unknown), [charging] or not, is in for [minimum] (0 for none). */
    fun band(
        level: Int,
        charging: Boolean,
        minimum: Int,
    ): Band =
        when {
            minimum == 0 || charging || level < 0 -> Band.OVER
            level < minimum -> Band.UNDER
            level < minimum + MARGIN -> Band.WITHIN
            else -> Band.OVER
        }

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

        /** Let the run go without the charger, at the time it had. */
        data object Release : Recheck
    }

    /**
     * A reading of the level while [run] waits for the charger: nothing else says when the level rose without it
     * (charged where the run could not go, then unplugged). [holdsBack]: the battery is under the minimum now.
     */
    fun recheck(
        run: ChargerRun,
        holdsBack: Boolean,
        paused: Boolean,
    ): Recheck =
        when {
            paused || run == ChargerRun.NONE -> Recheck.Stop
            run == ChargerRun.BEHIND_RUN || holdsBack -> Recheck.Again
            else -> Recheck.Release
        }
}
