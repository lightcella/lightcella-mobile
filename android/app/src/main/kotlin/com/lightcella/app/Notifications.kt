package com.lightcella.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/**
 * One channel for what needs the user, one notification at a time, gone once the cause is. Never for a lost network,
 * a busy server or one refused file: those fix themselves or show on the home screen.
 */
object Notifications {
    private const val NEEDS_YOU = "backup_needs_you"
    private const val PROGRESS = "backup_progress"
    private const val NEEDS_YOU_ID = 1
    const val PROGRESS_ID = 2
    private const val DAY_MILLIS = 24 * 3600 * 1000L

    fun createChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(NEEDS_YOU, "Backup needs you", NotificationManager.IMPORTANCE_DEFAULT),
        )
        // Android 14 shows a notification for as long as a backup the user started runs.
        manager.createNotificationChannel(
            NotificationChannel(PROGRESS, "Backing up", NotificationManager.IMPORTANCE_LOW),
        )
    }

    /** Shows what [problem] needs, or removes the notification when there is none or it has not lasted long enough. */
    fun update(
        context: Context,
        problem: Problem?,
        since: Long,
        now: Long,
    ) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (problem == null || (!problem.fixedOnPhone && now - since < DAY_MILLIS)) {
            manager.cancel(NEEDS_YOU_ID)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        manager.notify(
            NEEDS_YOU_ID,
            Notification
                .Builder(context, NEEDS_YOU)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Backup stopped")
                .setContentText(Messages.problem(problem))
                .setContentIntent(openApp(context))
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .build(),
        )
    }

    fun progress(context: Context): Notification =
        Notification
            .Builder(context, PROGRESS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Backing up")
            .setContentIntent(openApp(context))
            .setOngoing(true)
            .build()

    private fun openApp(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            0,
            Intent(
                context,
                MainActivity::class.java,
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
}

/** The app's own words for what happened. Server text is never shown. */
object Messages {
    fun problem(problem: Problem): String =
        when (problem) {
            Problem.DISCONNECTED -> "This phone is no longer connected."
            Problem.EXPIRED -> "The connection expired."
            Problem.NOT_PERMITTED -> "This account cannot upload."
            Problem.NO_PERMISSION -> "Lightcella can no longer see your photos."
            Problem.NO_LOCATION -> "Lightcella may not read where photos were taken."
            Problem.NO_FOLDER -> "Choose an upload folder in the web app."
            Problem.PAUSED -> "Uploads are paused in the web app."
            Problem.FULL -> "The server is full."
            Problem.UNSUPPORTED -> "This server is not supported."
            Problem.STOPPED_BY_SYSTEM -> "Android has not let Lightcella run for 15 days."
        }
}
