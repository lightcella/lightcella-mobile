package com.lightcella.app

import android.app.Application
import androidx.work.Configuration

class LightcellaApp :
    Application(),
    Configuration.Provider {
    // WorkManager's jobs keep to their own ids, away from the one of Back up now (Scheduler).
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setJobSchedulerJobIdRange(1000, 100_000).build()

    val store by lazy { BackupDatabase(this) }
    val credentials by lazy { Credentials(this) }
    val status by lazy { Status(this) }

    override fun onCreate() {
        super.onCreate()
        Notifications.createChannels(this)
        if (credentials.load() != null) {
            Scheduler.arm(this)
            checkStillAllowedToRun()
        }
    }

    /** The weekly job records each run; 15 days without one means something stops the app in the background. */
    private fun checkStillAllowedToRun() {
        val now = System.currentTimeMillis()
        val alive = status.aliveAt
        if (alive == 0L) {
            status.aliveAt = now
        } else if (now - alive > 15 * DAY_MILLIS && status.problem == null) {
            status.setProblem(Problem.STOPPED_BY_SYSTEM, now - DAY_MILLIS)
            Notifications.update(this, Problem.STOPPED_BY_SYSTEM, now - DAY_MILLIS, now)
        }
    }

    private companion object {
        const val DAY_MILLIS = 24 * 3600 * 1000L
    }
}
