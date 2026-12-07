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
    /** In the trash (Android 11+): listed only so its record goes, as one deleted would at the daily full listing. */
    val trashed: Boolean = false,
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

    /**
     * Whether it may be sent by a run that takes what was last modified up to [readyAt] (seconds since the epoch): it has
     * waited, or is already under way (hashed, or an upload to go on with), or the user picked it by hand. A longer
     * wait set later does not take back what was started. It waits from the modification time, but no later than from
     * when a scan first saw it: a file copied in with an old date does not wait, and one dated ahead of the clock does
     * not wait for a date still to come. An edit in place is sent again without waiting.
     */
    fun isReady(readyAt: Long) =
        minOf(media.mtimeSeconds, firstSeenAt) <= readyAt || contentHash != null || sessionId != null || pick != null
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

/**
 * Why a file is FAILED for itself, as [BackupRecord.error] keeps it. Other errors are whatever a read or the server
 * said. The texts are stored: changing one leaves the records already written with the old one.
 */
object FailReason {
    const val TYPE = "The server does not take this file type"
    const val TOO_LARGE = "Larger than the server accepts"
    const val EMPTY = "Empty file"
    const val HASH_MISMATCH = "The server computed another hash for this file, twice"
}
