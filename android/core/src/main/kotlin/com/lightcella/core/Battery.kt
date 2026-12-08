package com.lightcella.core

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * The minimum battery level a run needs, which WorkManager has no constraint for: a run that finds the battery under it
 * is queued for the charger instead, the one thing the platform can wait for that raises it.
 */
object Battery {
    /**
     * The ends of the setting. At [LOWEST] there is no minimum of the user's (Android's own "battery not low"
     * constraint still holds runs back on a low battery): the lowest real one is the step above it.
     */
    const val LOWEST = 15
    const val HIGHEST = 90

    /** How often a run waiting for the charger has the level read again, and how long one queued again for it waits. */
    val RECHECK = 30.minutes

    /**
     * How far over the minimum the level must be before a run that waits for the charger goes without it, so that a
     * level coming back by a point or two once a run stops does not start it again, and stop again. One step of the
     * setting, so that the highest minimum still lets a run go short of a full battery.
     */
    const val MARGIN = 5

    /** Where the battery stands against the user's minimum. */
    enum class Band {
        /** Under the minimum, not charging: no run starts, and one going stops. */
        UNDER,

        /**
         * From the minimum to under the minimum and [MARGIN], not charging: a run going goes on; one held waits, unless
         * Android starts it on a charger.
         */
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
}
