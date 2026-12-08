package com.lightcella.core

import com.lightcella.core.Battery.Band
import com.lightcella.core.RunQueue.Effect
import com.lightcella.core.RunQueue.Event
import com.lightcella.core.RunQueue.Head
import com.lightcella.core.RunQueue.JobStop
import com.lightcella.core.RunQueue.Kind
import com.lightcella.core.RunQueue.Manual
import com.lightcella.core.RunQueue.Mode
import com.lightcella.core.RunQueue.Observed
import com.lightcella.core.RunQueue.Phone
import com.lightcella.core.RunQueue.Recheck
import com.lightcella.core.RunQueue.Want
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * Every state of the queue, every event, every band and every guard: each has an answer, and every answer keeps the
 * rules the queue relies on. A cell left out of [RunQueue.step] shows here, not on a phone.
 */
class RunQueueTableTest {
    private val heads: List<Head?> =
        listOf(null) + Kind.entries.flatMap { kind -> listOf(Head(kind, running = false), Head(kind, running = true)) }

    private val tails: List<List<Kind>> =
        listOf(emptyList<Kind>()) + Kind.entries.map { listOf(it) } +
            listOf(listOf(Kind.PLAIN, Kind.FOR_CHARGER))

    private val rechecks = listOf(Recheck.NONE, Recheck(true, false), Recheck(false, true), Recheck(true, true))

    /** Every queue, the impossible ones included (a tail behind nothing): step answers them all. */
    private val queues =
        heads.flatMap { head ->
            tails.filter { head != null || it.isEmpty() }.flatMap { tail ->
                rechecks.map { Observed(head, tail, it) }
            }
        }

    private val phones =
        listOf(true, false).flatMap { setUp ->
            listOf(false, true).flatMap { paused ->
                Band.entries.flatMap { band ->
                    Manual.entries.flatMap { manual ->
                        listOf(false, true).map { runActive -> Phone(setUp, paused, band, manual, runActive) }
                    }
                }
            }
        }

    private val wants =
        listOf(Want.RunIn(Duration.ZERO), Want.RunIn(60.minutes), Want.Nothing(false), Want.Nothing(true))

    private val events: List<Event> =
        wants.flatMap { want -> listOf(Event.Wanted(want, keep = false), Event.Wanted(want, keep = true)) } +
            listOf(Event.SettingsChanged(false), Event.SettingsChanged(true)) +
            listOf(Event.Paused, Event.Resumed, Event.BackUpNow(false), Event.BackUpNow(true)) +
            Kind.entries.flatMap { listOf(Event.StartCheck(it, true), Event.StartCheck(it, false)) } +
            RunOutcome.entries.flatMap { outcome ->
                listOf(false, true).flatMap { current ->
                    listOf(false, true).flatMap { batteryStopped ->
                        listOf(false, true).flatMap { threw ->
                            wants.map { Event.RunEnded(current, outcome, batteryStopped, threw, it) }
                        }
                    }
                }
            } +
            RunOutcome.entries.flatMap { outcome ->
                JobStop.entries.flatMap { stop -> wants.map { Event.JobEnded(outcome, stop, it) } }
            } +
            listOf(Event.RecheckFired, Event.Disconnected, Event.Reconcile)

    @Test
    fun everyCellHasAnAnswerThatKeepsTheRules() {
        var cells = 0
        for (queue in queues) {
            for (phone in phones) {
                for (event in events) {
                    val effects =
                        try {
                            RunQueue.step(queue, phone, event)
                        } catch (e: RuntimeException) {
                            fail("$event on $queue, $phone threw $e")
                            return
                        }
                    check(queue, phone, event, effects)
                    cells++
                }
            }
        }
        assertTrue(cells > 100_000)
    }

    private fun check(
        queue: Observed,
        phone: Phone,
        event: Event,
        effects: List<Effect>,
    ) {
        val where by lazy { "$event on $queue, $phone: $effects" }
        ok(effects.isNotEmpty()) { "no answer: $where" }
        val fromWorker = event is Event.StartCheck || event is Event.RunEnded
        val finishes = effects.filterIsInstance<Effect.Finish>()
        val proceeds = effects.count { it == Effect.Proceed }
        if (fromWorker) {
            // A worker always learns what to answer WorkManager, or to go on: one, last.
            ok(finishes.size + proceeds == 1) { "one answer for the worker: $where" }
            ok(effects.last() is Effect.Finish || effects.last() == Effect.Proceed) { "the answer comes last: $where" }
        } else {
            ok(finishes.size + proceeds == 0) { "no worker to answer: $where" }
        }
        val enqueues = effects.filterIsInstance<Effect.Enqueue>()
        ok(enqueues.size <= 1) { "one run queued at most: $where" }
        enqueues.forEach { enqueue ->
            if (enqueue.mode == Mode.BEHIND_RUNNING) {
                // Behind the run going, and nothing else: a chain is what WorkManager fails as one.
                ok(queue.head?.running == true && queue.tail.isEmpty()) { "behind a run going only: $where" }
            }
            // Make before break: what is queued comes before what it stands in for is taken away.
            val at = effects.indexOf(enqueue)
            effects.take(at).forEach { before ->
                ok(before != Effect.CancelQueue && before != Effect.CancelRecheck && before != Effect.CancelJob) {
                    "queued before anything is taken away: $where"
                }
            }
        }
        effects.filterIsInstance<Effect.ArmRecheck>().forEach {
            ok(!queue.recheck.pending) { "one reading armed, not two: $where" }
            val forCharger =
                enqueues.any { e -> e.kind == Kind.FOR_CHARGER } ||
                    queue.held || Kind.FOR_CHARGER in queue.tail
            ok(forCharger) { "a reading only for a run that waits for the charger: $where" }
        }
        if (Effect.Release in effects) {
            // The head as read, or the worker itself, which knows its own kind.
            val forCharger =
                queue.head?.kind == Kind.FOR_CHARGER || (event as? Event.StartCheck)?.origin == Kind.FOR_CHARGER
            ok(forCharger) { "only a run for the charger is released: $where" }
        }
        if (phone.paused || !phone.setUp) {
            ok(
                enqueues.isEmpty() && Effect.Proceed !in effects &&
                    effects.none {
                        it is Effect.ArmRecheck
                    },
            ) { "nothing queued while paused or before the setup: $where" }
        }
        // A Back up now in the queue stays one, whatever replaces it.
        if (phone.manual == Manual.IN_QUEUE) {
            enqueues.filter { it.mode == Mode.REPLACE }.forEach {
                ok(it.kind == Kind.MANUAL || event is Event.SettingsChanged) { "a Back up now stays one: $where" }
            }
        }
        // The battery: under the minimum nothing but Back up now goes, and near it a run held stays held.
        val manual = phone.manual != Manual.NONE
        val minimumChanged = event is Event.SettingsChanged
        if (Effect.Release in effects) {
            ok(
                phone.band == Band.OVER || minimumChanged ||
                    (phone.band == Band.WITHIN && (event as? Event.StartCheck)?.origin == Kind.FOR_CHARGER),
            ) { "released under the margin off the charger: $where" }
        }
        if (phone.band == Band.UNDER && Effect.Proceed in effects) {
            ok((event as? Event.StartCheck)?.origin == Kind.MANUAL) { "a run goes under the minimum: $where" }
        }
        if (phone.band == Band.UNDER && !manual) {
            ok(enqueues.none { it.kind == Kind.PLAIN }) { "a plain run queued under the minimum: $where" }
        }
        val userAct = event is Event.BackUpNow || event == Event.Resumed || minimumChanged
        if (phone.band == Band.WITHIN && queue.held && !manual && !userAct) {
            ok(enqueues.none { it.kind == Kind.PLAIN }) { "a run held near the minimum let go: $where" }
        }
        // A chain waiting is Reconcile's to bring back to one run first.
        val oneWaiting = queue.tail.isEmpty() || queue.head?.running == true
        if (event == Event.RecheckFired && phone.band != Band.OVER && queue.held && oneWaiting && phone.setUp &&
            !phone.paused
        ) {
            ok(queue.recheck.pending || effects.any { it is Effect.ArmRecheck }) { "a run held unread: $where" }
        }
    }

    private fun ok(
        holds: Boolean,
        message: () -> String,
    ) {
        if (!holds) fail(message())
    }

    /** The answers are chosen state by state: a catch-all would answer a new state or event without anyone deciding. */
    @Test
    fun theDecisionsHaveNoCatchAll() {
        // Comments may name the construct; only code counts.
        val source =
            File("src/main/kotlin/com/lightcella/core/RunQueue.kt")
                .readText()
                .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
                .replace(Regex("""//.*"""), "")
        val catchAll = Regex("""\belse\s*->""")
        assertTrue("RunQueue.kt has an else -> branch", !catchAll.containsMatchIn(source))
    }
}
