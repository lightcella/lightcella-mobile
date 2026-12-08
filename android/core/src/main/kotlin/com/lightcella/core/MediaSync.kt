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
     * [scan] lists the items whose generation is above the first one it is given: all of them for 0. It answers the
     * first [PAGE] of those with a media id above the second, by media id, and none when there are no more.
     * [mountedVolumes] are the volumes it could read; records on the others are kept as they are.
     *
     * [startGeneration] is where the generations stood before the first page was read (below Android 11, the clock),
     * or 0 where that is not known: the listing then goes on from the newest generation it saw. Items changed while
     * the pages are read come above the first, so the next listing finds them; above the second, one changed behind
     * the cursor could be hidden by a newer item ahead of it.
     *
     * The index and the store are read in id order, a page and a batch at a time, and written as that goes. The one
     * case that waits is where files may be followed to other ids (see below): the changed records are held until
     * the end, and a key for every stored record.
     */
    fun sync(
        mountedVolumes: Set<String>,
        startGeneration: Long = 0,
        scan: (changedSince: Long, afterId: Long, limit: Int) -> List<ScannedMedia>,
    ) {
        val previous = store.scanPosition()?.takeIf { it.indexVersion == indexVersion }
        // A time of the last full listing that lies ahead is one from a clock that was wrong.
        val full = previous == null || now - previous.fullScanAt !in 0..FULL_SCAN_SECONDS
        val since = if (full) 0 else previous.generation
        val rules = store.rules()
        val default = store.defaultRule()
        val videos = store.videos()
        val readFrom = HashMap<Long, Long>()

        // Why only here: docs/adr/0002-photo-identity.md.
        // In another index (a new MediaStore, or below Android 10 a rebuilt one, which only a full listing can show)
        // ids may have moved to other files: an item whose id holds another file takes the record of the same name,
        // size and modification time, under whatever id it had. Only the key and the id are kept, not the records.
        // Without generations (below Android 11) an index may be rebuilt unseen, so it is looked for in each full listing.
        val sameFile = HashMap<Triple<String, Long, Long>, Long>()
        if (full && (previous == null || !generations)) {
            var after = 0L
            while (true) {
                val batch = store.records(after, BATCH)
                if (batch.isEmpty()) break
                after = batch.last().mediaId
                for (record in batch) sameFile.putIfAbsent(record.media.fileKey(), record.mediaId)
            }
        }
        // Where files may be followed to other ids, nothing is written before every record has been read as it was: a
        // record may be taken by an item of a lower id than its own, after that id was rewritten. With nothing stored
        // (a first scan) there is nothing to follow, and what is found is written as it comes.
        val deferring = sameFile.isNotEmpty()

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
                    BackupRecord(item, firstSeenAt = now).ruledBy(rules[item.folderId] ?: default, videos)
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
                        .ruledBy(rules[item.folderId] ?: default, videos)
                }

                // Another file that took the id: a new one.
                else -> {
                    BackupRecord(item, firstSeenAt = now).ruledBy(rules[item.folderId] ?: default, videos)
                }
            }
        }

        // Written as it goes under the position it had (a first one that says no full listing was made), so that a run
        // cut short leaves the next one to do it over; what is gone is dropped last, with the new position.
        val interim = previous ?: ScanPosition(indexVersion, 0, 0)
        val deferred = ArrayList<BackupRecord>()
        val gone = ArrayList<Long>()
        var generation = previous?.generation ?: 0
        var after = 0L
        var storeAfter = 0L
        var last = false
        while (!last) {
            val page = scan(since, after, PAGE)
            last = page.isEmpty()
            val upTo = if (last) Long.MAX_VALUE else page.last().mediaId
            generation = maxOf(generation, page.maxOfOrNull { it.generation } ?: 0)
            val (trashed, items) = page.partition { it.trashed }
            gone += trashed.map { it.mediaId }
            val known = HashMap<Long, BackupRecord>()
            if (full) {
                // The records of this range of ids, a batch at a time: those without an item are gone.
                val listed = items.mapTo(HashSet()) { it.mediaId } + trashed.map { it.mediaId }
                while (true) {
                    val batch = store.records(storeAfter, BATCH).takeWhile { it.mediaId <= upTo }
                    for (record in batch) {
                        if (record.mediaId in listed) {
                            known[record.mediaId] = record
                        } else if (record.media.volume in mountedVolumes) {
                            gone += record.mediaId
                        }
                    }
                    if (batch.isNotEmpty()) storeAfter = batch.last().mediaId
                    if (batch.size < BATCH) break
                }
                storeAfter = upTo
            } else {
                for (item in items) store.find(item.mediaId)?.let { known[it.mediaId] = it }
            }
            val saved = items.mapNotNull { changed(it, known[it.mediaId]) }
            if (deferring) {
                deferred += saved
            } else {
                if (saved.isNotEmpty()) store.saveScan(saved, emptyList(), interim, readFrom)
                readFrom.clear()
            }
            after = upTo
        }
        store.saveScan(
            deferred,
            gone,
            ScanPosition(
                indexVersion,
                when {
                    startGeneration <= 0 -> generation

                    // Generations only go up. A clock may be set back, and a position ahead of it would hide new
                    // photos until it caught up.
                    generations -> maxOf(previous?.generation ?: 0, startGeneration)

                    else -> startGeneration
                },
                if (full) now else previous.fullScanAt,
            ),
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
        const val PAGE = 1000
    }
}
