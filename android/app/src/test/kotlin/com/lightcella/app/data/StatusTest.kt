package com.lightcella.app.data

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkInfo
import com.lightcella.app.LightcellaApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class StatusTest {
    private val app = ApplicationProvider.getApplicationContext<LightcellaApp>()
    private val status = app.status

    @Test
    fun whyAndroidStoppedARun() {
        assertEquals(StopReason.NETWORK, StopReason.of(WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY))
        assertEquals(StopReason.TIME_LIMIT, StopReason.of(WorkInfo.STOP_REASON_TIMEOUT))
        assertEquals(StopReason.RESTRICTED, StopReason.of(WorkInfo.STOP_REASON_BACKGROUND_RESTRICTION))
        // The app or the user stopped it: nothing to explain.
        assertEquals(null, StopReason.of(WorkInfo.STOP_REASON_CANCELLED_BY_APP))
        assertEquals(null, StopReason.of(WorkInfo.STOP_REASON_USER))
        // A code from a later Android.
        assertEquals(StopReason.SYSTEM, StopReason.of(999))
    }

    @Test
    fun theStopReasonIsKept() {
        status.lastStopReason = StopReason.QUOTA
        assertEquals(StopReason.QUOTA, Status(app) { _, _, _ -> false }.lastStopReason)
        status.lastStopReason = null
        assertEquals(null, status.lastStopReason)
    }

    @Test
    fun namesAnotherVersionWroteReadAsNone() {
        app.getSharedPreferences("status", Context.MODE_PRIVATE).edit {
            putString("stop_reason", "GONE")
            putString("problem", "GONE")
        }
        assertEquals(null, status.lastStopReason)
        assertEquals(null, status.problem)
    }

    @Test
    fun clearForgetsEverythingAndTheNotification() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = app.getSystemService(NotificationManager::class.java)
        status.setProblem(Problem.NO_PERMISSION, 1000)
        status.serverVersion = "0.4.0"
        status.paused = true
        status.clear()
        assertEquals(null, status.problem)
        assertEquals(null, status.serverVersion)
        assertFalse(status.paused)
        assertEquals(0, shadowOf(manager).allNotifications.size)
        // The same problem after a new connection is posted again, though the last one was posted.
        status.setProblem(Problem.NO_PERMISSION, 2000)
        assertEquals(1, shadowOf(manager).allNotifications.size)
    }
}
