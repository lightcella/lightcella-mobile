package com.lightcella.core

/**
 * Keeps the store in step with the device's media index.
 *
 * A scan lists only what changed since the last one: by the index's own numbering of changes where it has one
 * ([generations], Android 11+), by date before. That cannot show an item that went away, or one an earlier scan never
 * saw, so the index is listed in full when it is another index than last time ([indexVersion] changed: ids and
 * generations start over, or the device went from dates to generations) and otherwise once a day.
 * A full listing drops the records of items that are gone from a mounted volume, and keeps what is known of the others,
 * hashes included.
 *
 * [now] is in seconds since the epoch.
 */
class MediaSync(
    private val store: BackupStore,
    indexVersion: String,
    generations: Boolean,
    private val now: Long,
) {
    private val indexVersion = "$indexVersion ${if (generations) "generations" else "dates"}"

    /**
     * [scan] lists the items whose generation is above the one it is given: all of them for 0. [mountedVolumes] are the
     * volumes it could read; records on the others are kept as they are.
     */
    fun sync(
        mountedVolumes: Set<String>,
        scan: (changedSince: Long) -> List<ScannedMedia>,
    ) {
        val previous = store.scanPosition()?.takeIf { it.indexVersion == indexVersion }
        // A time of the last full listing that lies ahead is one from a clock that was wrong.
        val full = previous == null || now - previous.fullScanAt !in 0..FULL_SCAN_SECONDS
        val scanned = scan(if (full) 0 else previous.generation)
        val (trashed, items) = scanned.partition { it.trashed }

        val known = if (full) store.all() else items.mapNotNull { store.find(it.mediaId) }.associateBy { it.mediaId }
        // In another index (a new MediaStore, or below Android 10 a rebuilt one, which only a full listing can show)
        // ids may have moved to other files: an item whose id holds another file takes the record of the same name,
        // size and modification time, under whatever id it had.
        val sameFile = if (full) known.values.groupBy { it.media.fileKey() } else emptyMap()
        val rules = store.rules()
        val default = store.defaultRule()
        val readFrom = HashMap<Long, Long>()
        val changed =
            items.mapNotNull { item ->
                val byId = known[item.mediaId]
                val record =
                    byId?.takeIf { it.media.fileKey() == item.fileKey() }
                        ?: sameFile[item.fileKey()]?.firstOrNull()
                        ?: byId
                when {
                    record == null -> {
                        BackupRecord(item, firstSeenAt = now).ruledBy(rules[item.folderId] ?: default)
                    }

                    record.media == item -> {
                        null
                    }

                    // A changed favourite or tag, or a column filled in by an update, leaves the bytes as they were.
                    record.media.fileKey() == item.fileKey() || (previous != null && record.media.sameBytes(item)) -> {
                        readFrom[item.mediaId] = record.mediaId
                        record.copy(media = item)
                    }

                    // Edited in place: the same photo with new bytes, sent again, and its new modification time makes it wait again.
                    previous != null && record.media.name == item.name -> {
                        readFrom[item.mediaId] = record.mediaId
                        BackupRecord(item, firstSeenAt = record.firstSeenAt, pick = record.pick)
                            .ruledBy(rules[item.folderId] ?: default)
                    }

                    // Another file that took the id: a new one.
                    else -> {
                        BackupRecord(item, firstSeenAt = now).ruledBy(rules[item.folderId] ?: default)
                    }
                }
            }
        // A record carried to another id leaves its old one, unless that id was listed again.
        val listed = items.mapTo(HashSet()) { it.mediaId }
        val gone =
            trashed.map { it.mediaId } +
                if (full) {
                    known.values
                        .filter {
                            it.mediaId !in listed && it.media.volume in mountedVolumes
                        }.map { it.mediaId }
                } else {
                    emptyList()
                }
        val generation = maxOf(previous?.generation ?: 0, scanned.maxOfOrNull { it.generation } ?: 0)
        store.saveScan(
            changed,
            gone,
            ScanPosition(indexVersion, generation, if (full) now else previous.fullScanAt),
            readFrom,
        )
    }

    /**
     * Drops the waiting records of items [media] says are deleted for good, which a full listing would show only once a
     * day: a file that waits for its turn may be deleted before it, and trying it would only fail and count against it.
     * A record with a pick is left to the user's own choice, and one already under way to the run that has it.
     */
    fun forgetGone(media: MediaReader) {
        var after: RecordCursor? = null
        while (true) {
            val batch = store.inState(BackupState.PENDING, after, BATCH)
            if (batch.isEmpty()) return
            after = batch.last().let { RecordCursor(it.media.takenMillis, it.mediaId) }
            val gone =
                media.gone(
                    batch
                        .filter {
                            it.pick == null && it.contentHash == null && it.sessionId == null
                        }.map { it.media },
                )
            if (gone.isNotEmpty()) store.remove(gone)
        }
    }

    private fun ScannedMedia.fileKey() = Triple(name, scannedSize, mtimeSeconds)

    private fun ScannedMedia.sameBytes(other: ScannedMedia) =
        scannedSize == other.scannedSize && mtimeSeconds == other.mtimeSeconds

    private companion object {
        const val FULL_SCAN_SECONDS = 24 * 3600L
        const val BATCH = 500
    }
}
