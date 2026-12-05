package com.lightcella.app.work

import android.Manifest
import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.lightcella.app.LightcellaApp
import com.lightcella.app.data.Problem
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** [Backup.checkProblems] reads the phone's permissions into the problem, and starts a run when one ends. */
@RunWith(RobolectricTestRunner::class)
class CheckProblemsTest {
    private val app = ApplicationProvider.getApplicationContext<LightcellaApp>()

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            app,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        // Connected and set up; checkProblems only asks whether a connection is stored.
        app.getSharedPreferences("credentials", Context.MODE_PRIVATE).edit { putString("connection", "sealed") }
        app.status.setupDone = true
    }

    private fun queued() =
        WorkManager
            .getInstance(app)
            .getWorkInfosForUniqueWork("backup")
            .get()
            .count { !it.state.isFinished }

    @Test
    fun accessTakenAwayThenGivenBack() {
        Backup.checkProblems(app, 1000)
        assertEquals(Problem.NO_PERMISSION, app.status.problem)
        assertEquals(0, queued())
        shadowOf(app).grantPermissions(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.ACCESS_MEDIA_LOCATION,
        )
        Backup.checkProblems(app, 2000)
        assertEquals(null, app.status.problem)
        assertEquals(1, queued())
    }

    @Test
    fun theFirstCheckStartsTheWeeklyJobsClock() {
        Backup.checkProblems(app, 1000)
        assertEquals(1000L, app.status.aliveAt)
    }

    @Test
    fun nothingBeforeSetUp() {
        app.status.setupDone = false
        Backup.checkProblems(app, 1000)
        assertEquals(null, app.status.problem)
    }
}
