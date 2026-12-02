package com.lightcella.app.ui.common

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.net.toUri

/** The app's page in the phone's settings, where its permissions are given. */
fun openAppSettings(context: Context) = context.startActivity(appSettings(context))

internal fun appSettings(context: Context): Intent =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

/** Opens [server] in the browser, where the photos are. */
fun openWebApp(
    context: Context,
    server: String,
) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, server.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        // No browser on the phone.
    }
}
