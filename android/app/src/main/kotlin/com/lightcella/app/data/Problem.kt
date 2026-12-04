package com.lightcella.app.data

import androidx.annotation.StringRes
import com.lightcella.app.R

/** Something that stops backups until the user or the server's owner acts. Network and busy errors are not. */
enum class Problem(
    /**
     * Only the user can fix it, on this phone: notified at once, and no run is tried until then. The others are the
     * server owner's or Android's to fix: notified once they have lasted a day, and tried hourly meanwhile.
     */
    val fixedOnPhone: Boolean,
) {
    /** The server refused the password: deleted, or the account disabled. */
    DISCONNECTED(true),

    /** The password's expiry date has passed. */
    EXPIRED(true),

    /** The account may not upload (a viewer). */
    NOT_PERMITTED(true),

    /** The media permission was taken back. */
    NO_PERMISSION(true),

    /**
     * Where photos were taken may not be read (Android 10+), and the user has not agreed to back up without it:
     * Android would hand over copies with the location taken out, under another hash than the originals.
     */
    NO_LOCATION(true),

    /** No upload folder is set for the account, or it is gone. */
    NO_FOLDER(false),

    PAUSED(false),

    FULL(false),

    /** Not a Lightcella server any more, or one whose upload API this app does not speak. */
    UNSUPPORTED(false),

    /** The server speaks only API contracts newer than this app's. */
    APP_BEHIND(false),

    /** The server speaks only API contracts older than this app's. */
    SERVER_BEHIND(false),

    /** The weekly job has not run for 15 days: the system or a battery saver stops the app. */
    STOPPED_BY_SYSTEM(false),
}

/** The app's own words for what happened. Server text is never shown. */
object Messages {
    @StringRes
    fun problem(problem: Problem): Int =
        when (problem) {
            Problem.DISCONNECTED -> R.string.problem_disconnected
            Problem.EXPIRED -> R.string.problem_expired
            Problem.NOT_PERMITTED -> R.string.problem_not_permitted
            Problem.NO_PERMISSION -> R.string.problem_no_permission
            Problem.NO_LOCATION -> R.string.problem_no_location
            Problem.NO_FOLDER -> R.string.problem_no_folder
            Problem.PAUSED -> R.string.problem_paused
            Problem.FULL -> R.string.problem_full
            Problem.UNSUPPORTED -> R.string.problem_unsupported
            Problem.APP_BEHIND -> R.string.problem_app_behind
            Problem.SERVER_BEHIND -> R.string.problem_server_behind
            Problem.STOPPED_BY_SYSTEM -> R.string.problem_stopped_by_system
        }
}
