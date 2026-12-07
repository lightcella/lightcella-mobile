package com.lightcella.app.work

import com.lightcella.app.data.Problem
import com.lightcella.core.UploadException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/** What a run's end means: which problem to tell about, when the next run goes, what the phone's state says. */
class RunDecisionsTest {
    @Test
    fun eachRefusalStandsForItsProblem() {
        val cases =
            listOf(
                UploadException.AuthRefused("401") to Problem.DISCONNECTED,
                UploadException.NotPermitted("403") to Problem.NOT_PERMITTED,
                UploadException.StorageFull("507") to Problem.FULL,
                UploadException.UnsupportedServer("not Lightcella") to Problem.UNSUPPORTED,
                UploadException.AppBehind() to Problem.APP_BEHIND,
                UploadException.ServerBehind() to Problem.SERVER_BEHIND,
                UploadException.DestinationUnavailable("uploads_paused") to Problem.PAUSED,
                UploadException.DestinationUnavailable("no_default") to Problem.NO_FOLDER,
                UploadException.DestinationUnavailable("target_missing") to Problem.NO_FOLDER,
            )
        for ((refusal, problem) in cases) assertEquals(refusal.message, problem, problemOf(refusal, expired = false))
    }

    @Test
    fun aRefusedPasswordPastItsExpiryIsExpired() {
        assertEquals(Problem.EXPIRED, problemOf(UploadException.AuthRefused("401"), expired = true))
    }

    @Test
    fun whatTheServerMayAnswerOtherwiseIsNoProblem() {
        val passing =
            listOf(
                UploadException.Busy(),
                UploadException.Blocked(),
                UploadException.InProgress(),
                UploadException.HashMismatch(null),
                UploadException.Rejected(400, "bad request"),
                UploadException.ServerError(500, "oops"),
            )
        for (refusal in passing) assertEquals(refusal.message, null, problemOf(refusal, expired = true))
    }

    @Test
    fun theNextRun() {
        assertEquals(15.minutes, Scheduler.nextRun(RunOutcome.BUSY))
        assertEquals(60.minutes, Scheduler.nextRun(RunOutcome.RETRY_LATER))
        assertEquals(null, Scheduler.nextRun(RunOutcome.DONE))
        assertEquals(null, Scheduler.nextRun(RunOutcome.STOPPED))
        assertEquals(null, Scheduler.nextRun(RunOutcome.NEEDS_USER))
    }

    @Test
    fun theNextRunIsTheSoonerOfTheHourlyRetryAndTheFirstPhotoToHaveWaitedEnough() {
        val soon = 10.minutes
        assertEquals(soon, Scheduler.nextRun(RunOutcome.DONE, ripening = soon))
        assertEquals(soon, Scheduler.nextRun(RunOutcome.RETRY_LATER, ripening = soon))
        assertEquals(60.minutes, Scheduler.nextRun(RunOutcome.RETRY_LATER, ripening = 2.hours))
        assertEquals(15.minutes, Scheduler.nextRun(RunOutcome.BUSY, ripening = soon))
    }

    private val day = 24 * 3600 * 1000L
    private val now = 100 * day

    private fun check(
        problem: Problem? = null,
        canRead: Boolean = true,
        location: Boolean = true,
        withoutLocation: Boolean = false,
        aliveAt: Long = now - day,
        uptime: Long = 2 * day,
    ) = checkedProblem(problem, canRead, location, withoutLocation, aliveAt, now, uptime)

    @Test
    fun aPhoneThatAllowsEverythingHasNoProblem() {
        val checked = check()
        assertEquals(null, checked.problem)
        assertFalse(checked.backUp)
    }

    @Test
    fun accessToThePhotosTakenAwayAndGivenBack() {
        assertEquals(Problem.NO_PERMISSION, check(canRead = false).problem)
        val back = check(Problem.NO_PERMISSION)
        assertEquals(null, back.problem)
        assertTrue(back.backUp)
    }

    @Test
    fun whereThePhotosWereTaken() {
        assertEquals(Problem.NO_LOCATION, check(location = false).problem)
        // The user agreed to back up without it.
        assertEquals(null, check(location = false, withoutLocation = true).problem)
        val back = check(Problem.NO_LOCATION)
        assertEquals(null, back.problem)
        assertTrue(back.backUp)
        assertTrue(check(Problem.NO_LOCATION, location = false, withoutLocation = true).backUp)
    }

    @Test
    fun noAccessToThePhotosComesBeforeTheLocation() {
        assertEquals(Problem.NO_PERMISSION, check(canRead = false, location = false).problem)
    }

    @Test
    fun anotherProblemIsLeftAlone() {
        val checked = check(Problem.FULL, canRead = false)
        assertEquals(Problem.FULL, checked.problem)
        assertFalse(checked.backUp)
    }

    @Test
    fun theWeeklyJobSilentFor15Days() {
        assertEquals(null, check(aliveAt = now - 15 * day).problem)
        assertEquals(Problem.STOPPED_BY_SYSTEM, check(aliveAt = now - 15 * day - 1).problem)
        // Just switched on after a trip: the job had no chance to run.
        assertEquals(null, check(aliveAt = now - 30 * day, uptime = day).problem)
        // Before the job ever ran.
        assertEquals(null, check(aliveAt = 0).problem)
    }

    @Test
    fun aRunSinceEndsTheSilence() {
        assertEquals(null, check(Problem.STOPPED_BY_SYSTEM, aliveAt = now - day).problem)
        assertEquals(null, check(Problem.STOPPED_BY_SYSTEM, aliveAt = now - 15 * day).problem)
        assertEquals(Problem.STOPPED_BY_SYSTEM, check(Problem.STOPPED_BY_SYSTEM, aliveAt = now - 20 * day).problem)
    }
}
