package com.lightcella.app.work

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.lightcella.app.MainActivity
import com.lightcella.app.R
import com.lightcella.app.data.Messages
import com.lightcella.app.data.Problem

/**
 * One channel for what needs the user, one notification at a time, gone once the cause is. Each problem is posted
 * once ([com.lightcella.app.data.Status.setProblem]): the home screen keeps showing it. Never for a lost network, a
 * busy server or one refused file: those fix themselves or show on the home screen.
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
            NotificationChannel(
                NEEDS_YOU,
                context.getString(R.string.notification_channel_needs_you),
                NotificationManager.IMPORTANCE_DEFAULT,
            ),
        )
        // Android 14 shows a notification for as long as a backup the user started runs.
        manager.createNotificationChannel(
            NotificationChannel(
                PROGRESS,
                context.getString(R.string.common_backing_up),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    /**
     * Shows what [problem] needs, or removes the notification when there is none or it has not lasted long enough.
     * True when it was shown.
     */
    fun update(
        context: Context,
        problem: Problem?,
        since: Long,
        now: Long,
    ): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (problem == null || (!problem.fixedOnPhone && now - since < DAY_MILLIS)) {
            manager.cancel(NEEDS_YOU_ID)
            return false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        manager.notify(
            NEEDS_YOU_ID,
            Notification
                .Builder(context, NEEDS_YOU)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(R.string.common_backup_stopped))
                .setContentText(context.getString(Messages.problem(problem)))
                .setContentIntent(openApp(context))
                .setAutoCancel(true)
                .build(),
        )
        return true
    }

    fun progress(context: Context): Notification =
        Notification
            .Builder(context, PROGRESS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.common_backing_up))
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
