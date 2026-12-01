package com.lightcella.core

import java.io.IOException
import java.util.concurrent.CancellationException
import kotlin.random.Random

/**
 * The network retries of one backup run, shared by all its calls, so a run on a bad connection gives up after a few
 * failures instead of a few per file. Each wait is random between 0 and a growing cap (full jitter), so phones that
 * lost the same Wi-Fi do not all come back at once.
 *
 * Waits go a second at a time, so a stop does not wait them out. Not thread safe: one run makes one call at a time.
 */
class RunRetries(
    private val sleep: (millis: Long) -> Unit = Thread::sleep,
    private val random: Random = Random.Default,
    private val shouldStop: () -> Boolean = { false },
) {
    private var used = 0

    /** Runs [call], and again after an [IOException] while the run has retries left. */
    fun <T> retrying(call: () -> T): T {
        while (true) {
            try {
                return call()
            } catch (e: IOException) {
                waitBeforeRetry(e)
            }
        }
    }

    /** Waits before a retry after [failure], or throws it when the run has none left. */
    fun waitBeforeRetry(failure: IOException) {
        // A call ended by a stop fails as an IOException too.
        if (shouldStop()) throw CancellationException("Stopped").apply { initCause(failure) }
        if (used >= CAPS_SECONDS.size) throw failure
        waitSeconds(random.nextLong(CAPS_SECONDS[used++] + 1))
    }

    /** Waits [seconds], a second at a time. */
    fun waitSeconds(seconds: Long) {
        repeat(seconds.toInt()) {
            if (shouldStop()) throw CancellationException("Stopped")
            sleep(1000)
        }
    }

    private companion object {
        val CAPS_SECONDS = longArrayOf(2, 8, 30)
    }
}
