package com.lightcella.core

/** The minimum battery level a run needs, which WorkManager has no constraint for. */
object Battery {
    /**
     * The ends of the setting. At [LOWEST] there is no minimum of the user's (Android's own "battery not low" still
     * holds runs back near 15 %): the lowest real one is the step above it.
     */
    const val LOWEST = 15
    const val HIGHEST = 90

    /** Whether a phone at [level] percent (-1 when unknown), [charging] or not, is too low for a run with [minimum]; 0 is none. */
    fun holdsBack(
        level: Int,
        charging: Boolean,
        minimum: Int,
    ) = minimum > 0 && !charging && level in 0 until minimum
}
