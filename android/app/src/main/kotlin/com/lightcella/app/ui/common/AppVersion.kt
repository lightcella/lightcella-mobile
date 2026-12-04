package com.lightcella.app.ui.common

import android.content.Context

/** This app's version name, as the user sees it in the app store: "0.1.0". */
fun appVersion(context: Context): String =
    context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
