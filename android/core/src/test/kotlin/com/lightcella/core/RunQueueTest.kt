package com.lightcella.core

import com.lightcella.core.Battery.Band
import com.lightcella.core.RunQueue.Effect
import com.lightcella.core.RunQueue.Effect.ArmRecheck
import com.lightcella.core.RunQueue.Effect.Enqueue
import com.lightcella.core.RunQueue.Effect.Finish
import com.lightcella.core.RunQueue.Effect.Ignored
import com.lightcella.core.RunQueue.Effect.Proceed
import com.lightcella.core.RunQueue.Effect.RecordBatteryStop
import com.lightcella.core.RunQueue.Effect.Release
import com.lightcella.core.RunQueue.Event.JobEnded
import com.lightcella.core.RunQueue.Event.RecheckFired
import com.lightcella.core.RunQueue.Event.RunEnded
import com.lightcella.core.RunQueue.Event.SettingsChanged
import com.lightcella.core.RunQueue.Event.StartCheck
import com.lightcella.core.RunQueue.Event.Wanted
import com.lightcella.core.RunQueue.Head
import com.lightcella.core.RunQueue.JobStop
import com.lightcella.core.RunQueue.Kind
import com.lightcella.core.RunQueue.Manual
import com.lightcella.core.RunQueue.Mode
import com.lightcella.core.RunQueue.Observed
import com.lightcella.core.RunQueue.Phone
import com.lightcella.core.RunQueue.Recheck
import com.lightcella.core.RunQueue.Result
import com.lightcella.core.RunQueue.Want
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** The start and the end of a run, cell by cell, in each band of the battery. */
class RunQueueTest {
    private fun phone(
        band: Band = Band.OVER,
        paused: Boolean = false,
        setUp: Boolean = true,
        manual: Manual = Manual.NONE,
    ) = Phone(setUp, paused, band, manual, runActive = false)

    private fun running(
        kind: Kind,
        tail: List<Kind> = emptyList(),
        recheck: Recheck = Recheck.NONE,
    ) = Observed(Head(kind, running = true), tail, recheck)

    private val success = Finish(Result.SUCCESS)
    private val retry = Finish(Result.RETRY)
    private val nothingFollows = listOf(Ignored("one already follows"), success)

    private fun step(
        queue: Observed,
        phone: Phone,
        event: RunQueue.Event,
    ) = RunQueue.step(queue, phone, event)

    private fun start(
        origin: Kind,
        band: Band,
        tail: List<Kind> = emptyList(),
        recheck: Recheck = Recheck.NONE,
    ) = step(running(origin, tail, recheck), phone(band), StartCheck(origin, current = true))

    private fun ended(
        outcome: RunOutcome,
        band: Band = Band.OVER,
        next: Want = Want.RunIn(60.minutes),
        tail: List<Kind> = emptyList(),
        batteryStopped: Boolean = false,
        threw: Boolean = false,
        current: Boolean = true,
        manual: Manual = Manual.NONE,
    ) = step(
        running(Kind.PLAIN, tail),
        phone(band, manual = manual),
        RunEnded(current, outcome, batteryStopped, threw, next),
    )

    // The start.

    @Test
    fun aPlainRunGoesOverTheMinimumAndInTheBand() {
        assertEquals(listOf(Proceed), start(Kind.PLAIN, Band.OVER))
        assertEquals(listOf(Proceed), start(Kind.PLAIN, Band.WITHIN))
    }

    @Test
    fun aPlainRunUnderTheMinimumWaitsForTheChargerAtOnceWithTheLevelReadAgain() {
        assertEquals(
            listOf(Enqueue(Kind.FOR_CHARGER, Duration.ZERO, Mode.BEHIND_RUNNING), ArmRecheck(Mode.REPLACE), success),
            start(Kind.PLAIN, Band.UNDER),
        )
    }

    /** On a charger at or over the minimum it goes: a charge limit in the band must not hold it for good. */
    @Test
    fun aRunForTheChargerThatFindsTheBatteryAtTheMinimumGoesUntagged() {
        assertEquals(listOf(Release, Proceed), start(Kind.FOR_CHARGER, Band.OVER))
        assertEquals(listOf(Release, Proceed), start(Kind.FOR_CHARGER, Band.WITHIN))
    }

    /** Android called the phone charging where the battery did not: the next must not start at once, over and over. */
    @Test
    fun aRunForTheChargerUnderTheMinimumWaitsAWhileBeforeTheNext() {
        assertEquals(
            listOf(
                Enqueue(Kind.FOR_CHARGER, Battery.RECHECK, Mode.BEHIND_RUNNING),
                ArmRecheck(Mode.REPLACE),
                success,
            ),
            start(Kind.FOR_CHARGER, Band.UNDER),
        )
    }

    @Test
    fun aBackUpNowGoesWhateverTheBattery() {
        for (band in Band.entries) assertEquals(listOf(Proceed), start(Kind.MANUAL, band))
    }

    @Test
    fun aRunThatWaitsForTheChargerQueuesNothingBehindOneAlreadyFollowing() {
        assertEquals(nothingFollows, start(Kind.PLAIN, Band.UNDER, tail = listOf(Kind.PLAIN)))
        assertEquals(nothingFollows, start(Kind.FOR_CHARGER, Band.UNDER, tail = listOf(Kind.PLAIN)))
    }

    @Test
    fun theLevelIsReadAgainOnceNotTwice() {
        val reading = Recheck(pending = false, running = true)
        assertEquals(ArmRecheck(Mode.BEHIND_RUNNING), start(Kind.PLAIN, Band.UNDER, recheck = reading)[1])
        val armed = Recheck(pending = true, running = false)
        assertEquals(
            listOf(Enqueue(Kind.FOR_CHARGER, Duration.ZERO, Mode.BEHIND_RUNNING), success),
            start(Kind.PLAIN, Band.UNDER, recheck = armed),
        )
    }

    /** WorkManager started it while a change replaced or stopped it: it does nothing, and its answer is not a success. */
    @Test
    fun aRunNoLongerTheHeadDoesNothing() {
        for (origin in Kind.entries) {
            assertEquals(
                listOf(Ignored("replaced or stopped"), retry),
                step(running(Kind.PLAIN), phone(Band.UNDER), StartCheck(origin, current = false)),
            )
        }
    }

    @Test
    fun nothingGoesWhilePausedOrBeforeTheSetup() {
        val event = StartCheck(Kind.PLAIN, current = true)
        assertEquals(listOf(Ignored("paused"), success), step(running(Kind.PLAIN), phone(paused = true), event))
        assertEquals(listOf(Ignored("not set up"), success), step(running(Kind.PLAIN), phone(setUp = false), event))
    }

    // The end.

    @Test
    fun theRunAfterOneIsQueuedBehindItAsTheBatteryStands() {
        assertEquals(
            listOf(Enqueue(Kind.PLAIN, 60.minutes, Mode.BEHIND_RUNNING), success),
            ended(RunOutcome.RETRY_LATER),
        )
        // In the band the run just went: the next is plain.
        assertEquals(
            listOf(Enqueue(Kind.PLAIN, 60.minutes, Mode.BEHIND_RUNNING), success),
            ended(RunOutcome.RETRY_LATER, Band.WITHIN),
        )
        assertEquals(
            listOf(Enqueue(Kind.FOR_CHARGER, 60.minutes, Mode.BEHIND_RUNNING), ArmRecheck(Mode.REPLACE), success),
            ended(RunOutcome.RETRY_LATER, Band.UNDER),
        )
        assertEquals(
            listOf(Enqueue(Kind.MANUAL, Duration.ZERO, Mode.BEHIND_RUNNING), success),
            ended(RunOutcome.DONE, Band.UNDER, Want.RunIn(Duration.ZERO), manual = Manual.IN_QUEUE),
        )
    }

    @Test
    fun aRunThatLeavesNothingQueuesNothing() {
        assertEquals(listOf(success), ended(RunOutcome.DONE, next = Want.Nothing(drop = false)))
    }

    /** Behind a run already following, another would make a chain WorkManager fails as one. */
    @Test
    fun aRunQueuesNothingBehindOneAlreadyFollowing() {
        assertEquals(nothingFollows, ended(RunOutcome.DONE, tail = listOf(Kind.FOR_CHARGER)))
    }

    /** A bug in the run: its retry is queued, and it ends as a success so what follows it is not failed with it. */
    @Test
    fun aRunThatThrewQueuesItsRetryAndSucceeds() {
        assertEquals(
            listOf(Enqueue(Kind.PLAIN, 60.minutes, Mode.BEHIND_RUNNING), success),
            ended(RunOutcome.RETRY_LATER, threw = true),
        )
    }

    @Test
    fun aRunStoppedForTheBatteryWaitsForTheCharger() {
        assertEquals(
            listOf(
                RecordBatteryStop,
                Enqueue(Kind.FOR_CHARGER, Duration.ZERO, Mode.BEHIND_RUNNING),
                ArmRecheck(Mode.REPLACE),
                success,
            ),
            ended(RunOutcome.STOPPED, Band.UNDER, batteryStopped = true),
        )
    }

    /** The watcher stopped it as it was ending anyway: it is taken as it ended (U6). */
    @Test
    fun aBatteryStopOfARunThatEndedAnywayIsTakenAsItEnded() {
        assertEquals(
            listOf(Enqueue(Kind.FOR_CHARGER, 60.minutes, Mode.BEHIND_RUNNING), ArmRecheck(Mode.REPLACE), success),
            ended(RunOutcome.RETRY_LATER, Band.UNDER, batteryStopped = true),
        )
    }

    /** Android stopped it too, or it was replaced: WorkManager runs it again, and it queues nothing. */
    @Test
    fun aRunNoLongerTheHeadQueuesNothingAndRetries() {
        assertEquals(
            listOf(Ignored("replaced or stopped"), retry),
            ended(RunOutcome.STOPPED, Band.UNDER, batteryStopped = true, current = false),
        )
        assertEquals(listOf(Ignored("replaced or stopped"), retry), ended(RunOutcome.DONE, current = false))
    }

    @Test
    fun aStopWithNoReasonCannotHappen() {
        val effects = ended(RunOutcome.STOPPED)
        assertTrue(effects.first() is Effect.Unreachable)
        assertEquals(retry, effects.last())
    }

    // The kind of a new run.

    @Test
    fun inTheBandARunIsHeldOnlyWhenOneIsHeldAlready() {
        val held = Observed(Head(Kind.FOR_CHARGER, running = false), emptyList(), Recheck.NONE)
        val plain = Observed(Head(Kind.PLAIN, running = false), emptyList(), Recheck.NONE)
        val heldBehind = Observed(Head(Kind.PLAIN, running = true), listOf(Kind.FOR_CHARGER), Recheck.NONE)
        // A run for the charger that started is not held: it went.
        val gone = Observed(Head(Kind.FOR_CHARGER, running = true), emptyList(), Recheck.NONE)
        assertEquals(Kind.FOR_CHARGER, RunQueue.kindOf(held, phone(Band.WITHIN)))
        assertEquals(Kind.FOR_CHARGER, RunQueue.kindOf(heldBehind, phone(Band.WITHIN)))
        assertEquals(Kind.PLAIN, RunQueue.kindOf(plain, phone(Band.WITHIN)))
        assertEquals(Kind.PLAIN, RunQueue.kindOf(gone, phone(Band.WITHIN)))
        assertEquals(Kind.PLAIN, RunQueue.kindOf(held, phone(Band.OVER)))
        assertEquals(Kind.FOR_CHARGER, RunQueue.kindOf(plain, phone(Band.UNDER)))
        assertEquals(Kind.MANUAL, RunQueue.kindOf(held, phone(Band.UNDER, manual = Manual.IN_QUEUE)))
    }

    // A reading of the level.

    private val reading = Recheck(pending = false, running = true)

    private fun recheck(
        head: Head?,
        band: Band,
        tail: List<Kind> = emptyList(),
        recheck: Recheck = reading,
        paused: Boolean = false,
    ) = step(Observed(head, tail, recheck), phone(band, paused = paused), RecheckFired)

    private val waitingForCharger = Head(Kind.FOR_CHARGER, running = false)

    @Test
    fun aRunWaitingForTheChargerGoesWithoutItOnceTheBatteryIsOverTheBand() {
        assertEquals(listOf(Release), recheck(waitingForCharger, Band.OVER))
    }

    @Test
    fun underOrInTheBandTheRunKeepsWaitingAndTheLevelIsReadAgainBehindThisReading() {
        for (band in listOf(Band.UNDER, Band.WITHIN)) {
            assertEquals(listOf(ArmRecheck(Mode.BEHIND_RUNNING)), recheck(waitingForCharger, band))
        }
        // One reading armed already, by a run queued meanwhile: not two.
        assertEquals(
            listOf(Ignored("a reading is armed already")),
            recheck(waitingForCharger, Band.UNDER, recheck = Recheck(true, true)),
        )
    }

    /** Behind a run going on, it is not released: replacing that run would stop it, and it reads the level itself. */
    @Test
    fun behindARunGoingTheRunForTheChargerKeepsWaiting() {
        for (band in Band.entries) {
            assertEquals(
                listOf(ArmRecheck(Mode.BEHIND_RUNNING)),
                recheck(Head(Kind.PLAIN, running = true), band, tail = listOf(Kind.FOR_CHARGER)),
            )
        }
    }

    @Test
    fun readingsStopOnceNothingWaitsForTheCharger() {
        val none = listOf(Ignored("nothing waits for the charger"))
        assertEquals(none, recheck(null, Band.UNDER))
        assertEquals(none, recheck(Head(Kind.PLAIN, running = false), Band.UNDER))
        assertEquals(none, recheck(Head(Kind.MANUAL, running = false), Band.UNDER))
        assertEquals(none, recheck(Head(Kind.PLAIN, running = true), Band.UNDER))
        // The run that waited started: it read the level itself.
        assertEquals(none, recheck(Head(Kind.FOR_CHARGER, running = true), Band.UNDER))
        assertEquals(listOf(Ignored("paused")), recheck(waitingForCharger, Band.OVER, paused = true))
    }

    // A run wanted for what the store has.

    private fun wanted(
        head: Head?,
        want: Want,
        keep: Boolean = false,
        band: Band = Band.OVER,
        runActive: Boolean = false,
        recheck: Recheck = Recheck.NONE,
    ) = step(
        Observed(head, emptyList(), recheck),
        Phone(setUp = true, paused = false, band, Manual.NONE, runActive),
        Wanted(want, keep),
    )

    private val soon = Want.RunIn(5.minutes)

    @Test
    fun aRunIsQueuedInPlaceOfTheOneWaiting() {
        for (head in listOf(null, Head(Kind.PLAIN, running = false))) {
            assertEquals(listOf(Enqueue(Kind.PLAIN, 5.minutes, Mode.REPLACE)), wanted(head, soon))
        }
    }

    /** A photo while a run waits for the charger: the new one waits too, and the level is read once, not twice. */
    @Test
    fun aRunWaitingForTheChargerIsReplacedByOneThatWaitsToo() {
        val armed = Recheck(pending = true, running = false)
        for (band in listOf(Band.UNDER, Band.WITHIN)) {
            assertEquals(
                listOf(Enqueue(Kind.FOR_CHARGER, 5.minutes, Mode.REPLACE)),
                wanted(waitingForCharger, soon, band = band, recheck = armed),
            )
        }
        assertEquals(
            listOf(Enqueue(Kind.FOR_CHARGER, 5.minutes, Mode.REPLACE), ArmRecheck(Mode.REPLACE)),
            wanted(null, soon, band = Band.UNDER),
        )
    }

    /** A queued run that stays needs nothing more: no reading of the level for a plain run (F9). */
    @Test
    fun aKeptRunStaysAsItIs() {
        for (kind in Kind.entries) {
            assertEquals(
                listOf(Ignored("a queued run stays")),
                wanted(Head(kind, running = false), soon, keep = true, band = Band.UNDER),
            )
        }
        assertEquals(
            listOf(Enqueue(Kind.FOR_CHARGER, 5.minutes, Mode.REPLACE), ArmRecheck(Mode.REPLACE)),
            wanted(null, soon, keep = true, band = Band.UNDER),
        )
    }

    /** A run going scanned before the change: it looks again when it ends, and is not replaced, which would stop it. */
    @Test
    fun aRunGoingIsToldToLookAgainNotReplaced() {
        val going = Head(Kind.PLAIN, running = true)
        assertEquals(listOf(Effect.NoteChanged), wanted(going, soon))
        assertEquals(listOf(Effect.NoteChanged), wanted(null, soon, runActive = true))
        assertEquals(listOf(Effect.NoteChanged), wanted(going, Want.Nothing(drop = true)))
        assertEquals(listOf(Ignored("a run is going")), wanted(going, soon, keep = true))
    }

    @Test
    fun aRunWithNothingToSendIsDroppedUnlessKeptForAReason() {
        val queued = Head(Kind.PLAIN, running = false)
        assertEquals(listOf(Effect.CancelQueue), wanted(queued, Want.Nothing(drop = true)))
        assertEquals(listOf(Effect.CancelQueue), wanted(waitingForCharger, Want.Nothing(drop = true)))
        // A Back up now that started, stopped by Android and queued again: no longer the user's ask.
        assertEquals(listOf(Effect.CancelQueue), wanted(Head(Kind.MANUAL, running = false), Want.Nothing(drop = true)))
        assertEquals(listOf(Ignored("kept for a reason")), wanted(queued, Want.Nothing(drop = false)))
        assertEquals(listOf(Ignored("nothing queued")), wanted(null, Want.Nothing(drop = true)))
    }

    // Back up now's job ends.

    private fun jobEnded(
        head: Head?,
        stop: JobStop,
        next: Want = Want.RunIn(60.minutes),
        band: Band = Band.OVER,
    ) = step(Observed(head, emptyList(), Recheck.NONE), phone(band), JobEnded(RunOutcome.RETRY_LATER, stop, next))

    /** F2: it appended behind the run waiting, which then held it back, and failed it if it failed. */
    @Test
    fun whatFollowsTheJobReplacesTheRunWaiting() {
        for (head in listOf(null, Head(Kind.PLAIN, running = false))) {
            assertEquals(listOf(Enqueue(Kind.PLAIN, 60.minutes, Mode.REPLACE)), jobEnded(head, JobStop.NONE))
        }
        assertEquals(
            listOf(Enqueue(Kind.FOR_CHARGER, 60.minutes, Mode.REPLACE), ArmRecheck(Mode.REPLACE)),
            jobEnded(waitingForCharger, JobStop.NONE, band = Band.UNDER),
        )
        // In the band, a run held back stays held.
        assertEquals(
            listOf(Enqueue(Kind.FOR_CHARGER, 60.minutes, Mode.REPLACE), ArmRecheck(Mode.REPLACE)),
            jobEnded(waitingForCharger, JobStop.NONE, band = Band.WITHIN),
        )
    }

    @Test
    fun aJobThatSentEverythingDropsTheRunWaitingForNothing() {
        val queued = Head(Kind.PLAIN, running = false)
        assertEquals(listOf(Effect.CancelQueue), jobEnded(queued, JobStop.NONE, Want.Nothing(drop = true)))
        assertEquals(listOf(Ignored("nothing to drop")), jobEnded(queued, JobStop.NONE, Want.Nothing(drop = false)))
        assertEquals(listOf(Ignored("nothing to drop")), jobEnded(null, JobStop.NONE, Want.Nothing(drop = true)))
    }

    @Test
    fun aJobStoppedLeavesWhatIsLeftToTheQueue() {
        assertEquals(listOf(Enqueue(Kind.PLAIN, Scheduling.RETRY, Mode.REPLACE)), jobEnded(null, JobStop.USER))
        assertEquals(listOf(Enqueue(Kind.PLAIN, Duration.ZERO, Mode.REPLACE)), jobEnded(null, JobStop.SYSTEM))
        assertEquals(listOf(Ignored("whoever stopped it saw to the queue")), jobEnded(null, JobStop.APP))
    }

    @Test
    fun aRunGoingInTheQueueQueuesWhatFollows() {
        for (stop in JobStop.entries) {
            assertEquals(
                listOf(Ignored("the run going queues what follows")),
                jobEnded(Head(Kind.PLAIN, running = true), stop),
            )
        }
    }

    // The user's acts.

    private fun act(
        queue: Observed,
        event: RunQueue.Event,
        band: Band = Band.OVER,
        manual: Manual = Manual.NONE,
        paused: Boolean = false,
        runActive: Boolean = false,
    ) = step(queue, Phone(setUp = true, paused, band, manual, runActive), event)

    private fun waiting(kind: Kind) = Observed(Head(kind, running = false), emptyList(), Recheck(true, false))

    private fun going(kind: Kind) = Observed(Head(kind, running = true), emptyList(), Recheck.NONE)

    @Test
    fun aSettingReplacesWhatWaitsAndWhatGoesAndKeepsAJobAJob() {
        for (queue in listOf(Observed.EMPTY, waiting(Kind.PLAIN), going(Kind.PLAIN))) {
            assertEquals(
                listOf(Enqueue(Kind.PLAIN, Duration.ZERO, Mode.REPLACE), Effect.CancelJob),
                act(queue, SettingsChanged(minimum = false)),
            )
        }
        assertEquals(
            listOf(Enqueue(Kind.PLAIN, Duration.ZERO, Mode.REPLACE), Effect.CancelJob, Effect.ScheduleJob),
            act(Observed.EMPTY, SettingsChanged(minimum = false), manual = Manual.AS_JOB),
        )
        // A run held back stays held: no way out of the wait through another setting.
        assertEquals(
            listOf(Enqueue(Kind.FOR_CHARGER, Duration.ZERO, Mode.REPLACE), Effect.CancelJob),
            act(waiting(Kind.FOR_CHARGER), SettingsChanged(minimum = false), Band.WITHIN),
        )
    }

    /** U3, U9: the minimum moves only what it holds back or lets go, and forgets that a run was held. */
    @Test
    fun theMinimumMovesOnlyWhatItHoldsOrLetsGo() {
        val minimum = SettingsChanged(minimum = true)
        assertEquals(listOf(Release), act(waiting(Kind.FOR_CHARGER), minimum, Band.OVER))
        assertEquals(listOf(Release), act(waiting(Kind.FOR_CHARGER), minimum, Band.WITHIN))
        assertEquals(
            listOf(Ignored("it still waits for the charger")),
            act(waiting(Kind.FOR_CHARGER), minimum, Band.UNDER),
        )
        assertEquals(
            listOf(Enqueue(Kind.FOR_CHARGER, Duration.ZERO, Mode.REPLACE)),
            act(waiting(Kind.PLAIN), minimum, Band.UNDER),
        )
        assertEquals(listOf(Ignored("unchanged")), act(waiting(Kind.PLAIN), minimum, Band.WITHIN))
        assertEquals(
            listOf(Ignored("a Back up now goes whatever the battery")),
            act(waiting(Kind.MANUAL), minimum, Band.UNDER),
        )
        assertEquals(listOf(Ignored("a run going goes on")), act(going(Kind.PLAIN), minimum, Band.WITHIN))
        assertEquals(
            listOf(Enqueue(Kind.FOR_CHARGER, Duration.ZERO, Mode.REPLACE), ArmRecheck(Mode.REPLACE)),
            act(going(Kind.PLAIN), minimum, Band.UNDER),
        )
        assertEquals(listOf(Ignored("nothing queued")), act(Observed.EMPTY, minimum, Band.UNDER))
    }

    @Test
    fun aPauseTakesEverythingAwayAndAResumeForgetsWhatWasHeld() {
        assertEquals(
            listOf(Effect.CancelQueue, Effect.CancelJob, Effect.CancelRecheck),
            act(waiting(Kind.FOR_CHARGER), RunQueue.Event.Paused, paused = true),
        )
        assertEquals(
            listOf(Effect.CancelJob, Effect.CancelRecheck),
            act(Observed.EMPTY, RunQueue.Event.Paused, paused = true),
        )
        assertEquals(
            listOf(Enqueue(Kind.PLAIN, Duration.ZERO, Mode.REPLACE)),
            act(waiting(Kind.FOR_CHARGER), RunQueue.Event.Resumed, Band.WITHIN),
        )
    }

    @Test
    fun backUpNowGoesThroughTheQueueOnlyWithoutAJobAndWithNoRunGoing() {
        assertEquals(
            listOf(Enqueue(Kind.MANUAL, Duration.ZERO, Mode.REPLACE)),
            act(waiting(Kind.FOR_CHARGER), RunQueue.Event.BackUpNow(asJob = false), Band.UNDER),
        )
        assertEquals(listOf(Ignored("the job runs it")), act(Observed.EMPTY, RunQueue.Event.BackUpNow(asJob = true)))
        assertEquals(
            listOf(Ignored("a run is going")),
            act(Observed.EMPTY, RunQueue.Event.BackUpNow(asJob = false), runActive = true),
        )
    }

    @Test
    fun disconnectingTakesEverythingAwayWhateverTheState() {
        for (paused in listOf(false, true)) {
            assertEquals(
                listOf(Effect.CancelQueue, Effect.CancelRecheck, Effect.CancelJob),
                act(going(Kind.PLAIN), RunQueue.Event.Disconnected, paused = paused),
            )
        }
    }

    // Back in order.

    private fun reconcile(
        queue: Observed,
        band: Band = Band.OVER,
        paused: Boolean = false,
    ) = act(queue, RunQueue.Event.Reconcile, band, paused = paused)

    private val inOrder = listOf(Ignored("in order"))

    @Test
    fun aQueueInOrderIsLeftAsItIs() {
        assertEquals(inOrder, reconcile(Observed.EMPTY))
        assertEquals(inOrder, reconcile(Observed(Head(Kind.PLAIN, running = false), emptyList(), Recheck.NONE)))
        assertEquals(inOrder, reconcile(waiting(Kind.FOR_CHARGER)))
        assertEquals(inOrder, reconcile(going(Kind.PLAIN)))
    }

    @Test
    fun theLevelIsReadWhileAndOnlyWhileARunWaitsForTheCharger() {
        val unread = Observed(Head(Kind.FOR_CHARGER, running = false), emptyList(), Recheck.NONE)
        assertEquals(listOf(ArmRecheck(Mode.REPLACE)), reconcile(unread))
        val behind = Observed(Head(Kind.PLAIN, running = true), listOf(Kind.FOR_CHARGER), Recheck.NONE)
        assertEquals(listOf(ArmRecheck(Mode.REPLACE)), reconcile(behind))
        assertEquals(listOf(Effect.CancelRecheck), reconcile(waiting(Kind.PLAIN)))
        assertEquals(listOf(Effect.CancelRecheck), reconcile(Observed(null, emptyList(), Recheck(true, false))))
    }

    /** F7: a run queued again after Android stopped it, with what its end queued behind it. */
    @Test
    fun aChainIsBroughtBackToOneRunUnlessARunGoes() {
        val chain = Observed(Head(Kind.PLAIN, running = false), listOf(Kind.PLAIN), Recheck.NONE)
        assertEquals(listOf(Enqueue(Kind.PLAIN, Duration.ZERO, Mode.REPLACE)), reconcile(chain))
        assertEquals(
            listOf(Enqueue(Kind.FOR_CHARGER, Duration.ZERO, Mode.REPLACE), ArmRecheck(Mode.REPLACE)),
            reconcile(chain, Band.UNDER),
        )
        val behindRun = Observed(Head(Kind.PLAIN, running = true), listOf(Kind.PLAIN, Kind.PLAIN), Recheck.NONE)
        assertEquals(listOf(Ignored("after the run")), reconcile(behindRun))
    }

    @Test
    fun pausedNothingWaitsAndNothingReadsTheLevel() {
        assertEquals(
            listOf(Effect.CancelQueue, Effect.CancelRecheck),
            reconcile(waiting(Kind.FOR_CHARGER), paused = true),
        )
        assertEquals(inOrder, reconcile(Observed.EMPTY, paused = true))
    }
}
