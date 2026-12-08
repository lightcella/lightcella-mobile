package com.lightcella.core

import kotlin.time.Duration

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
        /** A run held back for the charger is in the queue, and has not started. */
        val held: Boolean
            get() = (head?.kind == Kind.FOR_CHARGER && !head.running) || Kind.FOR_CHARGER in tail

        companion object {
            val EMPTY = Observed(head = null, tail = emptyList(), recheck = Recheck.NONE)
        }
    }

    /** A *Back up now* asked for and not started yet. */
    enum class Manual {
        NONE,

        /** It goes through the queue, as a run that starts at once whatever the battery. */
        IN_QUEUE,

        /** The system took it as a user-initiated job, outside the queue. */
        AS_JOB,
    }

    /** What the app knows of itself and the phone, read just now. */
    data class Phone(
        val setUp: Boolean,
        val paused: Boolean,
        val band: Battery.Band,
        val manual: Manual,
        /** A run holds the lock in this process. */
        val runActive: Boolean,
    )

    /** What the store wants next, from [Scheduling]. */
    sealed interface Want {
        data class RunIn(
            val delay: Duration,
        ) : Want

        /** Nothing to send. [drop]: a run queued for it has nothing left to do. */
        data class Nothing(
            val drop: Boolean,
        ) : Want
    }

    /** How *Back up now*'s job ended: on its own, or stopped by the user, by the system, or by the app. */
    enum class JobStop { NONE, USER, SYSTEM, APP }

    sealed interface Event {
        /**
         * The store wants a run: a photo changed, a rule changed, the wait changed, a scan, the weekly job. [keep]: a
         * run already queued stays, whatever its time.
         */
        data class Wanted(
            val want: Want,
            val keep: Boolean,
        ) : Event

        /**
         * A worker's first act. [origin]: the kind it was queued as. [current]: it is still the running head of the
         * queue, and not stopped.
         */
        data class StartCheck(
            val origin: Kind,
            val current: Boolean,
        ) : Event

        /** A worker's last act, after its run. [threw]: the run failed on a bug, and [outcome] stands in for it. */
        data class RunEnded(
            val current: Boolean,
            val outcome: RunOutcome,
            val batteryStopped: Boolean,
            val threw: Boolean,
            /** What [Scheduling.afterRun] wants after [outcome]. */
            val next: Want,
        ) : Event

        /**
         * A setting changed. [minimum]: it was the minimum battery, which forgets that a run was held back, and leaves
         * the rest as it is unless the new minimum holds it back; any other takes effect at once, on what waits and on
         * what goes.
         */
        data class SettingsChanged(
            val minimum: Boolean,
        ) : Event

        data object Paused : Event

        data object Resumed : Event

        /** *Back up now*, asked for: [asJob] when the system took it as a user-initiated job. */
        data class BackUpNow(
            val asJob: Boolean,
        ) : Event

        data object Disconnected : Event

        /**
         * After every other event, and from the app's start: the queue brought back to what the others keep it as. At
         * most one run waits, and the level is read while, and only while, one waits for the charger.
         */
        data object Reconcile : Event

        /** *Back up now*'s job ended, after a run outside the queue. [next]: what [Scheduling.afterRun] wants. */
        data class JobEnded(
            val outcome: RunOutcome,
            val stop: JobStop,
            val next: Want,
        ) : Event

        /** The battery recheck's first act: the level read again while a run may wait for the charger. */
        data object RecheckFired : Event
    }

    /** How a run is queued: in place of what is there, or behind the run going. */
    enum class Mode { REPLACE, BEHIND_RUNNING }

    /** What the worker answers WorkManager. */
    enum class Result { SUCCESS, RETRY }

    sealed interface Effect {
        data class Enqueue(
            val kind: Kind,
            val runIn: Duration,
            val mode: Mode,
        ) : Effect

        /** The head loses its tag and its need for the charger, in place, at the time it had. */
        data object Release : Effect

        data object CancelQueue : Effect

        data class ArmRecheck(
            val mode: Mode,
        ) : Effect

        data object CancelRecheck : Effect

        data object ScheduleJob : Effect

        data object CancelJob : Effect

        /** Photos changed during a run: it looks again when it ends. */
        data object NoteChanged : Effect

        data object RecordBatteryStop : Effect

        /** The worker goes on to the backup itself. */
        data object Proceed : Effect

        data class Finish(
            val result: Result,
        ) : Effect

        data class Ignored(
            val reason: String,
        ) : Effect

        /** A cell the queue cannot reach. Logged on a phone; a test fails on it. */
        data class Unreachable(
            val reason: String,
        ) : Effect
    }

    /**
     * What [event] does to [queue] on [phone]: effects only, in order, a new run always queued before what it stands in
     * for is taken away. The next state is what is read once they are applied.
     */
    fun step(
        queue: Observed,
        phone: Phone,
        event: Event,
    ): List<Effect> {
        // Whatever the state: they set it.
        when (event) {
            Event.Paused -> {
                return paused(queue)
            }

            Event.Disconnected -> {
                return listOf(Effect.CancelQueue, Effect.CancelRecheck, Effect.CancelJob)
            }

            Event.Reconcile -> {
                return reconcile(queue, phone)
            }

            is Event.Wanted, is Event.SettingsChanged, Event.Resumed, is Event.BackUpNow, is Event.StartCheck,
            is Event.RunEnded, is Event.JobEnded, Event.RecheckFired,
            -> {}
        }
        if (!phone.setUp) return listOf(Effect.Ignored("not set up")) + finishOf(event, Result.SUCCESS)
        if (phone.paused) return listOf(Effect.Ignored("paused")) + finishOf(event, Result.SUCCESS)
        return when (event) {
            Event.Paused, Event.Disconnected, Event.Reconcile -> emptyList()

            is Event.SettingsChanged -> settingsChanged(queue, phone, event)

            // Nothing is held after a pause: the user's act.
            Event.Resumed -> replaceWith(queue, phone, Duration.ZERO, forgetHeld = true)

            is Event.BackUpNow -> backUpNow(phone, event)

            is Event.Wanted -> wanted(queue, phone, event)

            is Event.StartCheck -> startCheck(queue, phone, event)

            is Event.RunEnded -> runEnded(queue, phone, event)

            is Event.JobEnded -> jobEnded(queue, phone, event)

            Event.RecheckFired -> recheckFired(queue, phone)
        }
    }

    /** The answer a worker owes WorkManager after [event], if it came from one. */
    private fun finishOf(
        event: Event,
        result: Result,
    ): List<Effect> =
        when (event) {
            is Event.StartCheck, is Event.RunEnded -> listOf(Effect.Finish(result))

            is Event.Wanted, is Event.JobEnded, Event.RecheckFired, is Event.SettingsChanged, Event.Paused,
            Event.Resumed, is Event.BackUpNow, Event.Disconnected, Event.Reconcile,
            -> emptyList()
        }

    private fun wanted(
        queue: Observed,
        phone: Phone,
        event: Event.Wanted,
    ): List<Effect> {
        // A run going (in the queue, or Back up now's job) scanned before the change: it looks again when it ends,
        // rather than be replaced, which would stop it.
        if (queue.head?.running == true || phone.runActive) {
            return listOf(if (event.keep) Effect.Ignored("a run is going") else Effect.NoteChanged)
        }
        val head = queue.head
        return when (val want = event.want) {
            is Want.RunIn -> {
                if (head != null && event.keep) {
                    listOf(Effect.Ignored("a queued run stays"))
                } else {
                    replaceWith(queue, phone, want.delay)
                }
            }

            is Want.Nothing -> {
                if (head == null) {
                    listOf(Effect.Ignored("nothing queued"))
                } else if (!want.drop) {
                    listOf(Effect.Ignored("kept for a reason"))
                } else {
                    when (head.kind) {
                        Kind.PLAIN, Kind.FOR_CHARGER -> listOf(Effect.CancelQueue)
                        Kind.MANUAL -> listOf(Effect.Unreachable("a Back up now waiting is a reason to keep it"))
                    }
                }
            }
        }
    }

    private fun startCheck(
        queue: Observed,
        phone: Phone,
        event: Event.StartCheck,
    ): List<Effect> {
        if (!event.current) return listOf(Effect.Ignored("replaced or stopped"), Effect.Finish(Result.RETRY))
        val head = queue.head
        if (head == null || !head.running) {
            return listOf(Effect.Unreachable("a current run is the running head"), Effect.Finish(Result.RETRY))
        }
        return when (event.origin) {
            Kind.MANUAL -> {
                listOf(Effect.Proceed)
            }

            Kind.PLAIN -> {
                when (phone.band) {
                    // A new run starts in the band: only one held back waits for more.
                    Battery.Band.OVER, Battery.Band.WITHIN -> listOf(Effect.Proceed)

                    Battery.Band.UNDER -> waitForCharger(queue, Duration.ZERO)
                }
            }

            Kind.FOR_CHARGER -> {
                when (phone.band) {
                    // It goes as a plain run: stopped later for another reason, it must not come back held. Within the
                    // margin too: the margin is for going without the charger, and Android says the phone is on one
                    // (a charge limit in the margin would hold it for good).
                    Battery.Band.OVER, Battery.Band.WITHIN -> {
                        listOf(Effect.Release, Effect.Proceed)
                    }

                    // Android called the phone charging where the battery did not (a charge limit, a weak port), and
                    // would start the next at once, over and over: it waits a while instead.
                    Battery.Band.UNDER -> {
                        waitForCharger(queue, Battery.RECHECK)
                    }
                }
            }
        }
    }

    private fun runEnded(
        queue: Observed,
        phone: Phone,
        event: Event.RunEnded,
    ): List<Effect> {
        // WorkManager queued it again, or something replaced it: what comes next is not this run's to say.
        if (!event.current) return listOf(Effect.Ignored("replaced or stopped"), Effect.Finish(Result.RETRY))
        if (queue.head?.running != true) {
            return listOf(Effect.Unreachable("a current run is the running head"), Effect.Finish(Result.RETRY))
        }
        // A bug in the run: what it owes is queued as for any run that left files, and it ends as a success, as
        // WorkManager fails what is queued behind a run that fails.
        if (event.threw) return next(queue, phone, event.next)
        return when (event.outcome) {
            RunOutcome.STOPPED -> {
                if (event.batteryStopped) {
                    listOf(Effect.RecordBatteryStop) + waitForCharger(queue, Duration.ZERO)
                } else {
                    // Stopped by Android or the app, it is not current: WorkManager runs it again.
                    listOf(Effect.Unreachable("stopped with no reason"), Effect.Finish(Result.RETRY))
                }
            }

            // Stopped for the battery too late to matter: it ended as it would have.
            RunOutcome.DONE, RunOutcome.RETRY_LATER, RunOutcome.BUSY, RunOutcome.NEEDS_USER -> {
                next(queue, phone, event.next)
            }
        }
    }

    /**
     * What follows *Back up now*'s job. It ran outside the queue: what follows it replaces the run waiting there, which
     * would else hold it back, and never queues behind it, which would make a chain.
     */
    private fun jobEnded(
        queue: Observed,
        phone: Phone,
        event: Event.JobEnded,
    ): List<Effect> {
        if (queue.head?.running == true) return listOf(Effect.Ignored("the run going queues what follows"))
        return when (event.stop) {
            // Whoever stopped it (pause, a settings change, disconnecting) saw to the queue.
            JobStop.APP -> {
                listOf(Effect.Ignored("whoever stopped it saw to the queue"))
            }

            // The user stopped it from its notification: what is left goes with the hourly retry.
            JobStop.USER -> {
                replaceWith(queue, phone, Scheduling.RETRY)
            }

            // What is left goes with the queue, as soon as its constraints allow.
            JobStop.SYSTEM -> {
                replaceWith(queue, phone, Duration.ZERO)
            }

            JobStop.NONE -> {
                when (val next = event.next) {
                    is Want.RunIn -> {
                        replaceWith(queue, phone, next.delay)
                    }

                    // A run queued for photos the job sent would only connect for nothing.
                    is Want.Nothing -> {
                        val head = queue.head
                        if (head == null || !next.drop) {
                            listOf(Effect.Ignored("nothing to drop"))
                        } else {
                            when (head.kind) {
                                Kind.PLAIN, Kind.FOR_CHARGER -> listOf(Effect.CancelQueue)
                                Kind.MANUAL -> listOf(Effect.Ignored("a Back up now waits"))
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * A run in [runIn] in place of the one waiting. One held back in the band stays held, as the new one stands for it,
     * unless [forgetHeld].
     */
    private fun replaceWith(
        queue: Observed,
        phone: Phone,
        runIn: Duration,
        forgetHeld: Boolean = false,
    ): List<Effect> {
        val kind = kindOf(queue, phone, forgetHeld)
        return listOf(Effect.Enqueue(kind, runIn, Mode.REPLACE)) + recheckFor(kind, queue)
    }

    private fun reconcile(
        queue: Observed,
        phone: Phone,
    ): List<Effect> {
        val head = queue.head
        val reading = queue.recheck.pending || queue.recheck.running
        if (!phone.setUp || phone.paused) {
            val effects =
                (if (head != null) listOf(Effect.CancelQueue) else emptyList()) +
                    (if (queue.recheck.pending) listOf(Effect.CancelRecheck) else emptyList())
            return effects.ifEmpty { listOf(Effect.Ignored("in order")) }
        }
        if (head == null) {
            return listOf(if (queue.recheck.pending) Effect.CancelRecheck else Effect.Ignored("in order"))
        }
        if (head.running) {
            // More than one behind a run going: left to it, as replacing would stop it; a process death between an
            // append and its answer is the only way there.
            if (queue.tail.size > 1) return listOf(Effect.Ignored("after the run"))
            return if (Kind.FOR_CHARGER in queue.tail && !reading) {
                recheckFor(Kind.FOR_CHARGER, queue)
            } else {
                listOf(Effect.Ignored("in order"))
            }
        }
        // A run waiting with others behind it (it was stopped and is queued again, with what its end queued): one run
        // in place of the chain, which WorkManager would fail as one.
        if (queue.tail.isNotEmpty()) return replaceWith(queue, phone, Duration.ZERO)
        return when (head.kind) {
            Kind.FOR_CHARGER -> {
                if (reading) listOf(Effect.Ignored("in order")) else recheckFor(Kind.FOR_CHARGER, queue)
            }

            Kind.PLAIN, Kind.MANUAL -> {
                if (queue.recheck.pending) listOf(Effect.CancelRecheck) else listOf(Effect.Ignored("in order"))
            }
        }
    }

    /** Nothing goes, nothing waits, and nothing reads the level; the flag is written already. */
    private fun paused(queue: Observed): List<Effect> =
        (if (queue.head != null) listOf(Effect.CancelQueue) else emptyList()) +
            listOf(Effect.CancelJob, Effect.CancelRecheck)

    private fun settingsChanged(
        queue: Observed,
        phone: Phone,
        event: Event.SettingsChanged,
    ): List<Effect> {
        if (!event.minimum) {
            // The run waiting takes the new constraints, and one going stops (it goes on from the server's offset), so
            // turning mobile data off takes effect at once. A Back up now waiting for its job stays one, with the new
            // network.
            val job =
                when (phone.manual) {
                    Manual.AS_JOB -> listOf(Effect.CancelJob, Effect.ScheduleJob)
                    Manual.NONE, Manual.IN_QUEUE -> listOf(Effect.CancelJob)
                }
            return replaceWith(queue, phone, Duration.ZERO) + job
        }
        // The minimum: a run held under the old one goes if the level is at or over the new one; nothing else moves
        // unless the new minimum holds it back.
        val head = queue.head ?: return listOf(Effect.Ignored("nothing queued"))
        val kind = kindOf(queue, phone, forgetHeld = true)
        if (head.running) {
            // The run going stops if the battery is now under the minimum, as its watcher would at the next reading.
            return when (phone.band) {
                Battery.Band.UNDER -> {
                    if (head.kind == Kind.MANUAL) {
                        listOf(Effect.Ignored("a Back up now goes whatever the battery"))
                    } else {
                        replaceWith(queue, phone, Duration.ZERO, forgetHeld = true)
                    }
                }

                Battery.Band.WITHIN, Battery.Band.OVER -> {
                    listOf(Effect.Ignored("a run going goes on"))
                }
            }
        }
        return when (head.kind) {
            Kind.MANUAL -> {
                listOf(Effect.Ignored("a Back up now goes whatever the battery"))
            }

            Kind.FOR_CHARGER -> {
                when (kind) {
                    Kind.FOR_CHARGER -> listOf(Effect.Ignored("it still waits for the charger"))

                    // In place, at the time it had.
                    Kind.PLAIN, Kind.MANUAL -> listOf(Effect.Release)
                }
            }

            Kind.PLAIN -> {
                when (kind) {
                    Kind.FOR_CHARGER -> replaceWith(queue, phone, Duration.ZERO, forgetHeld = true)
                    Kind.PLAIN, Kind.MANUAL -> listOf(Effect.Ignored("unchanged"))
                }
            }
        }
    }

    private fun backUpNow(
        phone: Phone,
        event: Event.BackUpNow,
    ): List<Effect> {
        if (event.asJob) return listOf(Effect.Ignored("the job runs it"))
        if (phone.runActive) return listOf(Effect.Ignored("a run is going"))
        return listOf(Effect.Enqueue(Kind.MANUAL, Duration.ZERO, Mode.REPLACE))
    }

    /**
     * A reading of the level while a run may wait for the charger: nothing else says when the level rose without it
     * (charged where the run could not go, then unplugged). The next reading is queued behind this one.
     */
    private fun recheckFired(
        queue: Observed,
        phone: Phone,
    ): List<Effect> {
        val head = queue.head ?: return listOf(Effect.Ignored("nothing waits for the charger"))
        if (head.running) {
            // Behind a run going on, which reads the level as it goes; replacing it would stop that one.
            return if (Kind.FOR_CHARGER in queue.tail) {
                readAgain(queue)
            } else {
                listOf(Effect.Ignored("nothing waits for the charger"))
            }
        }
        return when (head.kind) {
            Kind.PLAIN, Kind.MANUAL -> {
                listOf(Effect.Ignored("nothing waits for the charger"))
            }

            Kind.FOR_CHARGER -> {
                when (phone.band) {
                    // It goes without the charger, at the time it had.
                    Battery.Band.OVER -> listOf(Effect.Release)

                    Battery.Band.UNDER, Battery.Band.WITHIN -> readAgain(queue)
                }
            }
        }
    }

    /** The run that follows one ending, queued behind it. */
    private fun next(
        queue: Observed,
        phone: Phone,
        want: Want,
    ): List<Effect> =
        when (want) {
            is Want.Nothing -> {
                listOf(Effect.Finish(Result.SUCCESS))
            }

            is Want.RunIn -> {
                if (queue.tail.isNotEmpty()) {
                    listOf(Effect.Ignored("one already follows"), Effect.Finish(Result.SUCCESS))
                } else {
                    val kind = kindOf(queue, phone)
                    listOf(Effect.Enqueue(kind, want.delay, Mode.BEHIND_RUNNING)) +
                        recheckFor(kind, queue) + Effect.Finish(Result.SUCCESS)
                }
            }
        }

    /** The run that found the battery too low queued again behind itself, for the charger, in [runIn]. */
    private fun waitForCharger(
        queue: Observed,
        runIn: Duration,
    ): List<Effect> {
        if (queue.tail.isNotEmpty()) return listOf(Effect.Ignored("one already follows"), Effect.Finish(Result.SUCCESS))
        return listOf(Effect.Enqueue(Kind.FOR_CHARGER, runIn, Mode.BEHIND_RUNNING)) +
            recheckFor(Kind.FOR_CHARGER, queue) + Effect.Finish(Result.SUCCESS)
    }

    /**
     * The kind of a new run. Under the minimum it waits for the charger; in the band only when one is held back
     * already, which it stands in for: a run going ends, and the one that follows starts in the band.
     */
    internal fun kindOf(
        queue: Observed,
        phone: Phone,
        forgetHeld: Boolean = false,
    ): Kind {
        if (phone.manual == Manual.IN_QUEUE) return Kind.MANUAL
        return when (phone.band) {
            Battery.Band.UNDER -> Kind.FOR_CHARGER
            Battery.Band.WITHIN -> if (queue.held && !forgetHeld) Kind.FOR_CHARGER else Kind.PLAIN
            Battery.Band.OVER -> Kind.PLAIN
        }
    }

    /** The next reading of the level, unless one is armed already. */
    private fun readAgain(queue: Observed): List<Effect> =
        recheckFor(Kind.FOR_CHARGER, queue).ifEmpty { listOf(Effect.Ignored("a reading is armed already")) }

    /** The level read again while a run of [kind] waits for the charger: one reading armed, not two. */
    private fun recheckFor(
        kind: Kind,
        queue: Observed,
    ): List<Effect> =
        when (kind) {
            Kind.PLAIN, Kind.MANUAL -> {
                emptyList()
            }

            Kind.FOR_CHARGER -> {
                if (queue.recheck.pending) {
                    emptyList()
                } else {
                    // Behind one reading now, which would else be stopped.
                    listOf(Effect.ArmRecheck(if (queue.recheck.running) Mode.BEHIND_RUNNING else Mode.REPLACE))
                }
            }
        }
}
