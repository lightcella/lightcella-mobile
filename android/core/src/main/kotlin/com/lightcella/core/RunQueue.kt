package com.lightcella.core

/**
 * The backup queue as decisions see it: the runs WorkManager holds, and the battery recheck beside them. Read from
 * the platform each time ([Observed]), never stored.
 */
object RunQueue {
    enum class Kind {
        /** Queued for what the store has waiting, under the user's network and charging settings. */
        PLAIN,

        /** Held back because the battery was under the user's minimum: it waits for the charger. */
        FOR_CHARGER,

        /** A *Back up now* that went through the queue: at once, whatever the battery. */
        MANUAL,
    }

    /** The one work of the backup chain that is not blocked. */
    data class Head(
        val kind: Kind,
        val running: Boolean,
    )

    /** The battery recheck chain. Both can be true: one running, the next already behind it. */
    data class Recheck(
        val pending: Boolean,
        val running: Boolean,
    ) {
        companion object {
            val NONE = Recheck(pending = false, running = false)
        }
    }

    /** What was read from the platform, just now. */
    data class Observed(
        val head: Head?,
        /** Works blocked behind the head, in no order: none or one by design. */
        val tail: List<Kind>,
        val recheck: Recheck,
    ) {
        companion object {
            val EMPTY = Observed(head = null, tail = emptyList(), recheck = Recheck.NONE)
        }
    }
}
