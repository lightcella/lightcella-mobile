package com.lightcella.core

/** A photo or video as the device's media index lists it. */
data class ScannedMedia(
    val mediaId: Long,
    /** The storage volume it is on ("external_primary", an SD card's id). */
    val volume: String,
    /** The folder it is in: [folderId] for rules, [folderName] for the server ("Camera"). */
    val folderId: Long,
    val folderName: String?,
    val video: Boolean,
    val name: String,
    val mtimeSeconds: Long,
    /** When it was taken, in milliseconds since the epoch; when it was added where that is unknown. */
    val takenMillis: Long,
    /** Changes whenever the item does: its MediaStore generation, or its modification time where there are none. */
    val generation: Long,
    val scannedSize: Long,
    /** Where the folder is on its volume ("DCIM/Camera"), to tell folders of one name apart; null when unknown. */
    val folderPath: String? = null,
)

/** [code] is how a store keeps the state: fixed, whatever the order here. */
enum class BackupState(
    val code: Int,
) {
    /** To hash, ask the server about, and send. */
    PENDING(0),

    /** The server has these bytes: sent by this app, or already there. */
    UPLOADED(1),

    /** In a folder, or from a time, that the folder rules leave out. */
    EXCLUDED(4),

    /**
     * The owner deleted this photo on the server and chose not to have it uploaded again. Not an error: asked about
     * again once a day and when the user asks, and PENDING again once the server no longer says so.
     */
    BLOCKED(3),

    /**
     * Not sent, and not tried on every run: a type or size the server does not take, a hash the server disagrees
     * with, or failures run after run. [BackupRecord.error] says why. Tried again after a week, or once the item,
     * the server's version or the password changes.
     */
    FAILED(2),
    ;

    companion object {
        fun of(code: Int): BackupState = entries.first { it.code == code }
    }
}

/** What the app remembers about one item. */
data class BackupRecord(
    val media: ScannedMedia,
    /** When a scan first saw the item, in seconds since the epoch. *From now on* rules compare it. */
    val firstSeenAt: Long,
    val state: BackupState = BackupState.PENDING,
    /** Of the bytes read when hashing, with their count in [size]; null until then. */
    val contentHash: String? = null,
    val size: Long? = null,
    /** The upload session of a file sent in parts, to go on with in a later run. */
    val sessionId: String? = null,
    /** The server's photo, once it has one and says so. */
    val photoId: Long? = null,
    /** Why the last try did not get it to the server. */
    val error: String? = null,
    /** Runs in a row in which this file could not be read or the server would not take it. */
    val attempts: Int = 0,
    /** When it became FAILED, in seconds since the epoch. */
    val failedAt: Long? = null,
    /** Chosen for this item by hand; wins over its folder's rule. Kept by the store: see [BackupStore.save]. */
    val pick: Pick? = null,
) {
    val mediaId get() = media.mediaId
}

/** A choice made for one item by hand. [code] is how a store keeps it. */
enum class Pick(
    val code: Int,
) {
    /** Backed up whatever its folder's rule. */
    ALWAYS(1),

    /** Never sent from now on, whatever its folder's rule. What the server has already stays there. */
    NEVER(2),

    /**
     * [ALWAYS], and sent once although deleted in the web app with no upload again (BLOCKED): the user agreed to undo
     * that. [ALWAYS] once the server has answered ([BackupStore.saveAnswered]), so a later delete in the web app holds.
     */
    ANYWAY(3),
    ;

    companion object {
        fun of(code: Int): Pick = entries.first { it.code == code }
    }
}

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

    /** Every record, by media id. */
    fun all(): Map<Long, BackupRecord>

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

    /** How many records are in [state]. */
    fun count(state: BackupState): Int

    /** The folder rules by folder id, and the one for folders without a rule. Changed through [setRule]. */
    fun rules(): Map<Long, FolderRule>

    fun defaultRule(): FolderRule

    /**
     * Sets the rule of [folderId], and updates the records it covers. Null is the rule of folders made later: the
     * folders already there keep the one they had, which is written down for them first.
     */
    fun setRule(
        folderId: Long?,
        rule: FolderRule,
    ) {
        if (folderId == null) {
            val before = defaultRule()
            val ruled = rules().keys
            all()
                .values
                .map { it.media.folderId }
                .distinct()
                .filter { it !in ruled }
                .forEach { saveRule(it, before) }
        }
        saveRule(folderId, rule)
        val rules = rules()
        val default = defaultRule()
        for (record in all().values) {
            if (folderId != null && record.media.folderId != folderId) continue
            val ruled = record.ruledBy(rules[record.media.folderId] ?: default)
            if (ruled != record) save(ruled)
        }
    }

    fun saveRule(
        folderId: Long?,
        rule: FolderRule,
    )

    /** The server version and password the FAILED records were last tried with; null before the first run. */
    var server: String?

    /** FAILED records become PENDING again, from their first try, except those whose [BackupRecord.failedAt] is in [recent]. */
    fun retryFailed(recent: LongRange)

    /** When the BLOCKED records were last asked about, in seconds since the epoch; null before the first time. */
    var blockedCheckedAt: Long?
}

/** [record] under the rule its folder has now. What [BackupStore.save] and [BackupStore.saveScan] store. */
fun BackupStore.ruledByNow(record: BackupRecord): BackupRecord =
    record.ruledBy(rules()[record.media.folderId] ?: defaultRule())

/**
 * [this] as its [BackupRecord.pick], or else [rule], has it: PENDING if taken in, EXCLUDED if not. A FAILED item left
 * out is EXCLUDED too; the other states are not the rules' to change.
 */
fun BackupRecord.ruledBy(rule: FolderRule): BackupRecord {
    val taken =
        when (pick) {
            Pick.ALWAYS, Pick.ANYWAY -> true
            Pick.NEVER -> false
            null -> rule.includes(this)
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
