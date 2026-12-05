package com.lightcella.app

import android.Manifest
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import com.lightcella.app.data.Problem
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class ProblemNotificationTest {
    private val app = ApplicationProvider.getApplicationContext<LightcellaApp>()
    private val manager get() = app.getSystemService(NotificationManager::class.java)
    private val shown get() = shadowOf(manager).allNotifications.size
    private val day = 24 * 3600 * 1000L

    @Before
    fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        app.status.clear()
    }

    /** What the user does with a swipe. */
    private fun dismiss() = manager.cancelAll()

    @Test
    fun aDismissedProblemIsNotPostedAgain() {
        app.status.setProblem(Problem.NO_PERMISSION, 1000)
        assertEquals(1, shown)
        dismiss()
        app.status.setProblem(Problem.NO_PERMISSION, 2000)
        app.status.setProblem(Problem.NO_PERMISSION, 3000)
        assertEquals(0, shown)
    }

    @Test
    fun aProblemThatComesBackIsPostedAgain() {
        app.status.setProblem(Problem.NO_PERMISSION, 1000)
        dismiss()
        app.status.setProblem(null, 2000)
        app.status.setProblem(Problem.NO_PERMISSION, 3000)
        assertEquals(1, shown)
    }

    @Test
    fun anotherProblemIsPosted() {
        app.status.setProblem(Problem.NO_PERMISSION, 1000)
        dismiss()
        app.status.setProblem(Problem.NO_LOCATION, 2000)
        assertEquals(1, shown)
    }

    @Test
    fun theOwnersProblemIsPostedOnceAfterADay() {
        app.status.setProblem(Problem.FULL, 1000)
        assertEquals(0, shown)
        app.status.setProblem(Problem.FULL, 1000 + day)
        assertEquals(1, shown)
        dismiss()
        app.status.setProblem(Problem.FULL, 1000 + day + 3600_000)
        app.status.setProblem(Problem.FULL, 1000 + 2 * day)
        assertEquals(0, shown)
    }

    @Test
    fun aClearedProblemTakesItsNotificationAway() {
        app.status.setProblem(Problem.NO_PERMISSION, 1000)
        app.status.setProblem(null, 2000)
        assertEquals(0, shown)
    }
}
