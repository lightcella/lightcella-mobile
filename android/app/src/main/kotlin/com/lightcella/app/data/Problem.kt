package com.lightcella.app.data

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

    /** Not a Lightcella server any more, or one this app no longer speaks to. */
    UNSUPPORTED(false),

    /** The weekly job has not run for 15 days: the system or a battery saver stops the app. */
    STOPPED_BY_SYSTEM(false),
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
