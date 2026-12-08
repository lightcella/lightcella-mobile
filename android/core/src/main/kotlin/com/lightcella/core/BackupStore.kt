package com.lightcella.core

/**
 * Where a scan stopped: the media index it read, the highest generation it saw there, and when the index was last
 * listed in full (seconds since the epoch).
 */
data class ScanPosition(
    val indexVersion: String,
    val generation: Long,
    val fullScanAt: Long,
)

/** Where a walk through records in backup order stopped: newest taken first, then by id. */
data class RecordCursor(
    val takenMillis: Long,
    val mediaId: Long,
)

/** The app's records. One instance per process; calls may come from several threads. */

interface BackupStore {
    fun scanPosition(): ScanPosition?

    fun find(mediaId: Long): BackupRecord?

    /** Up to [limit] records with a media id above [after], by media id. */
    fun records(
        after: Long,
        limit: Int,
    ): List<BackupRecord>

    /**
     * Stores [items] under the rules as they are then, replacing the records they have, drops the records of [gone],
     * and stores [position], together. [readFrom] gives, for each item made from a stored record, the id that record
     * is under (another one when the index was rebuilt): the item takes the [BackupRecord.pick] stored there as it is
     * when written, so a pick set during the scan is kept and follows its file. Items not in it keep their own.
     */
    fun saveScan(
        items: List<BackupRecord>,
        gone: Collection<Long>,
        position: ScanPosition,
        readFrom: Map<Long, Long>,
    )

    /** Drops the records of [mediaIds], whatever their state: their items are gone. */
    fun remove(mediaIds: Collection<Long>)

    /** Up to [limit] records in [state] after [after] (from the start when null), newest taken first. */
    fun inState(
        state: BackupState,
        after: RecordCursor?,
        limit: Int,
    ): List<BackupRecord>

    /**
     * Stores [record] over the one it was read from, with the folder rules as they are when it is written
     * ([ruledByNow]) and the pick stored for its id: a run writes back records it read earlier, and a rule or a pick
     * changed meanwhile must not be undone by it. Nor a scan: when the stored record has another
     * [ScannedMedia.generation] (the file changed) or there is none (it is gone), nothing is written.
     */
    fun save(record: BackupRecord)

    /** Sets the pick of the items of [mediaIds] (null to follow the folder again), and their state with it. */
    fun setPick(
        mediaIds: Collection<Long>,
        pick: Pick?,
    )

    /**
     * Stores [record] as [save] does, with the server's answer to a request made with [BackupRecord.pick]: if that was
     * [Pick.ANYWAY] and still is, it is [Pick.ALWAYS] from now on, in the same write. A pick changed since stays.
     */
    fun saveAnswered(record: BackupRecord)

    /**
     * What the PENDING records are for a run taking what was modified up to [readyAt], in one pass: see [Pending]. Those
     * a scan first saw after [seenAfter] count as not yet sent in [Pending.firstToRipen], ready or not: they are new,
     * whatever their date.
     */
    fun pending(
        readyAt: Long,
        seenAfter: Long = Long.MAX_VALUE,
    ): Pending

    /** How many records are in [state]. */
    fun count(state: BackupState): Int

    /** The folder rules by folder id, and the one for folders without a rule. Changed through [setRule]. */
    fun rules(): Map<Long, FolderRule>

    fun defaultRule(): FolderRule

    /**
     * Sets the rule of [folderId], and puts the records it covers under it ([ruledBy]). Null is the rule of folders
     * made later: the folders already there keep the one they had, which is written down for them first.
     */
    fun setRule(
        folderId: Long?,
        rule: FolderRule,
    )

    /** Whether videos are backed up: off leaves them out whatever their folder's rule, unless picked by hand. */
    fun videos(): Boolean

    /** Sets [videos], and puts the records it covers under it ([ruledBy]). */
    fun setVideos(on: Boolean)

    /** The server version and password the FAILED records were last tried with; null before the first run. */
    var server: String?

    /** FAILED records become PENDING again, from their first try, except those whose [BackupRecord.failedAt] is in [recent]. */
    fun retryFailed(recent: LongRange)

    /**
     * UPLOADED records become PENDING again, with the hash they had, so the next run asks the server about each and
     * sends only what it lacks. What the rules and picks now leave out, BLOCKED records, picks and rules stay as they are.
     */
    fun requeueSent()

    /** When the BLOCKED records were last asked about, in seconds since the epoch; null before the first time. */
    var blockedCheckedAt: Long?
}

/** How many records are PENDING, how many of those are ready, and when the first one still to come is. */
data class Pending(
    val total: Int,
    /** How many a run takes now: see [BackupRecord.isReady]. */
    val ready: Int,
    /** The earliest time the records not ready wait from, or first seen after the last run; null when none. */
    val firstToRipen: Long?,
)

/** [record] under the rule its folder has now. What [BackupStore.save] and [BackupStore.saveScan] store. */
fun BackupStore.ruledByNow(record: BackupRecord): BackupRecord =
    record.ruledBy(rules()[record.media.folderId] ?: defaultRule(), videos())
