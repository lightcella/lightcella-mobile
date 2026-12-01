package com.lightcella.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CancellationException
import kotlin.random.Random

class RunRetriesTest {
    /** Always draws the largest wait allowed. */
    private val longest =
        object : Random() {
            override fun nextBits(bitCount: Int) = 0

            override fun nextLong(until: Long) = until - 1
        }

    @Test
    fun waitsUpTo2Then8Then30SecondsThenGivesUp() {
        val sleeps = mutableListOf<Long>()
        val retries = RunRetries(sleep = { sleeps += it }, random = longest)
        var calls = 0
        try {
            retries.retrying<Unit> {
                calls++
                throw IOException("down")
            }
            fail("Expected the last failure")
        } catch (_: IOException) {
        }
        assertEquals(4, calls)
        assertEquals(2 + 8 + 30, sleeps.size)
        assertTrue(sleeps.all { it == 1000L })
    }

    @Test
    fun theBudgetIsSharedByTheWholeRun() {
        val retries = RunRetries(sleep = {})
        var failures = 3
        retries.retrying { if (failures-- > 0) throw IOException("down") }
        try {
            retries.retrying<Unit> { throw IOException("down again") }
            fail("Expected no retry left")
        } catch (_: IOException) {
        }
    }

    @Test
    fun aStopEndsTheWait() {
        var stop = false
        val retries = RunRetries(sleep = { stop = true }, random = longest, shouldStop = { stop })
        try {
            retries.retrying<Unit> { throw IOException("down") }
            fail("Expected a stop")
        } catch (_: CancellationException) {
        }
    }
}
