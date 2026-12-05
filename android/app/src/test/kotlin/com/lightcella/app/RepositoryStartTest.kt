package com.lightcella.app

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RepositoryStartTest {
    @Test
    fun theRepositoryStartsOnTheMainThread() {
        // A coroutine's uncaught exception goes to the thread's handler: on a phone, a crash.
        val uncaught = mutableListOf<Throwable>()
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught += e }
        try {
            ApplicationProvider
                .getApplicationContext<LightcellaApp>()
                .repository.state.value
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
        }
        assertEquals(emptyList<Throwable>(), uncaught)
    }
}
