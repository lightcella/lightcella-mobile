package com.lightcella.app

import android.app.Application
import android.app.job.JobScheduler
import android.os.Build
import androidx.work.Configuration
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import com.lightcella.app.data.BackupDatabase
import com.lightcella.app.data.Credentials
import com.lightcella.app.data.Status
import com.lightcella.app.data.thumbnailLoader
import com.lightcella.app.work.Notifications
import com.lightcella.app.work.QueueThread
import com.lightcella.app.work.Scheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class LightcellaApp :
    Application(),
    Configuration.Provider,
    SingletonImageLoader.Factory {
    // WorkManager's jobs keep to their own ids, away from the one of Back up now (Scheduler).
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setJobSchedulerJobIdRange(1000, 100_000).build()

    val store by lazy { BackupDatabase(this) }
    val credentials by lazy { Credentials(this) }
    val status by lazy { Status(this) { problem, since, now -> Notifications.update(this, problem, since, now) } }

    /** What the screens share; its work outlives them, so a change the user made is carried out after they leave. */
    val repository by lazy {
        BackupRepository(this, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), Dispatchers.IO)
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader = thumbnailLoader(context)

    override fun onCreate() {
        super.onCreate()
        Notifications.createChannels(this)
        // No Keystore here: this runs on the main thread at every start, background ones included.
        if (credentials.exists() && status.setupDone) QueueThread.post { Scheduler.arm(this) }
        // Back up now's job does not outlive a reboot; the request it was for would show as starting for ever.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            status.startRequested &&
            status.startByJob &&
            getSystemService(JobScheduler::class.java).getPendingJob(Scheduler.JOB_ID) == null
        ) {
            status.startRequested = false
        }
    }
}
