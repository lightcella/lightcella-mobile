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
    private val generations: Boolean,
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

        val rules = store.rules()
        val default = store.defaultRule()
        val readFrom = HashMap<Long, Long>()
        val ordered = items.sortedBy { it.mediaId }
        // In another index (a new MediaStore, or below Android 10 a rebuilt one, which only a full listing can show)
        // ids may have moved to other files: an item whose id holds another file takes the record of the same name,
        // size and modification time, under whatever id it had. Only the key and the id are kept, not the records.
        // Without generations (below Android 11) an index may be rebuilt unseen (below 10 it has no version), so it is looked for in each full listing.
        val matching = full && (previous == null || !generations)
        val sameFile = HashMap<Triple<String, Long, Long>, Long>()
        if (matching) {
            var after = 0L
            while (true) {
                val batch = store.records(after, BATCH)
                if (batch.isEmpty()) break
                after = batch.last().mediaId
                for (record in batch) sameFile.putIfAbsent(record.media.fileKey(), record.mediaId)
            }
        }

        fun changed(
            item: ScannedMedia,
            byId: BackupRecord?,
        ): BackupRecord? {
            val record =
                byId?.takeIf { it.media.fileKey() == item.fileKey() }
                    ?: sameFile[item.fileKey()]?.let { if (it == byId?.mediaId) byId else store.find(it) }
                    ?: byId
            return when {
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

                // Edited in place: the same photo with new bytes, sent again.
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

        val generation = maxOf(previous?.generation ?: 0, scanned.maxOfOrNull { it.generation } ?: 0)
        val position = ScanPosition(indexVersion, generation, if (full) now else previous.fullScanAt)
        val gone = trashed.mapTo(ArrayList()) { it.mediaId }
        if (!full) {
            val known = items.mapNotNull { store.find(it.mediaId) }.associateBy { it.mediaId }
            store.saveScan(ordered.mapNotNull { changed(it, known[it.mediaId]) }, gone, position, readFrom)
            return
        }
        // A full listing merges the index and the store in id order, a batch of records at a time. Written as it goes,
        // under the position it had (a first one that says no full listing was made), so that a run cut short leaves
        // the next one to do it over; what is gone is dropped last, after every record has been looked at once.
        // Where files are followed to other ids, nothing is written before every record has been read as it was: a
        // record may be taken by an item of a lower id than its own, after that id was rewritten.
        val deferred = ArrayList<BackupRecord>()
        val interim = previous ?: ScanPosition(indexVersion, 0, 0)
        var after = 0L
        var next = 0
        var last = false
        while (!last) {
            val batch = store.records(after, BATCH)
            last = batch.size < BATCH
            val upTo = if (last) Long.MAX_VALUE else batch.last().mediaId
            val known = batch.associateBy { it.mediaId }
            val start = next
            while (next < ordered.size && ordered[next].mediaId <= upTo) next++
            val range = ordered.subList(start, next)
            val listed = range.mapTo(HashSet()) { it.mediaId }
            for (record in batch) {
                if (record.mediaId !in listed && record.media.volume in mountedVolumes) gone += record.mediaId
            }
            val saved = range.mapNotNull { changed(it, known[it.mediaId]) }
            if (matching) {
                deferred += saved
            } else {
                if (saved.isNotEmpty()) store.saveScan(saved, emptyList(), interim, readFrom)
                readFrom.clear()
            }
            after = upTo
        }
        store.saveScan(deferred, gone, position, readFrom)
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
