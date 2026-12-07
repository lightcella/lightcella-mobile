package com.lightcella.core

/** Which items of a folder to back up. */
sealed class FolderRule {
    object Off : FolderRule()

    /** Items a scan first saw at or after [setAt] (seconds since the epoch): what is new since the rule was set. */
    class FromNow(
        val setAt: Long,
    ) : FolderRule()

    /** Items taken at or after [sinceMillis]. */
    class Since(
        val sinceMillis: Long,
    ) : FolderRule()

    object Everything : FolderRule()

    fun includes(record: BackupRecord): Boolean =
        when (this) {
            Off -> false
            is FromNow -> record.firstSeenAt >= setAt
            is Since -> record.media.takenMillis >= sinceMillis
            Everything -> true
        }
}

/**
 * [this] as its [BackupRecord.pick], or else [rule], has it: PENDING if taken in, EXCLUDED if not. A FAILED item left
 * out is EXCLUDED too; the other states are not the rules' to change. With no [videos], a video is left out whatever
 * its rule, but not one picked by hand.
 */
fun BackupRecord.ruledBy(
    rule: FolderRule,
    videos: Boolean = true,
): BackupRecord {
    val taken =
        when (pick) {
            Pick.ALWAYS, Pick.ANYWAY -> true
            Pick.NEVER -> false
            null -> rule.includes(this) && (videos || !media.video)
        }
    val wanted = if (taken) BackupState.PENDING else BackupState.EXCLUDED
    return when (state) {
        BackupState.PENDING, BackupState.EXCLUDED -> copy(state = wanted)

        // The user agreed to send it although it was deleted in the web app.
        BackupState.BLOCKED -> if (pick == Pick.ANYWAY) copy(state = BackupState.PENDING, attempts = 0) else this

        // A file that failed, in a folder now left out, is no longer one to report.
        BackupState.FAILED -> if (wanted == BackupState.EXCLUDED) copy(state = wanted) else this

        else -> this
    }
}
