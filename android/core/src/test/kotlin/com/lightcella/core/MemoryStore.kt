package com.lightcella.core

/** The [BackupStore] contract, in memory, for tests. */
class MemoryStore : BackupStore {
    val records = sortedMapOf<Long, BackupRecord>()
    private var position: ScanPosition? = null
    private val rules = mutableMapOf<Long, FolderRule>()
    private var default: FolderRule = FolderRule.Everything

    override fun scanPosition() = position

    override fun find(mediaId: Long) = records[mediaId]

    override fun count(state: BackupState) = records.values.count { it.state == state }

    override fun pending(
        readyAt: Long,
        seenAfter: Long,
    ): Pending {
        val pending = records.values.filter { it.state == BackupState.PENDING }
        val first =
            pending
                .filter {
                    it.contentHash == null && it.sessionId == null && it.pick == null &&
                        (!it.isReady(readyAt) || it.firstSeenAt > seenAfter)
                }.minOfOrNull { minOf(it.media.mtimeSeconds, it.firstSeenAt) }
        return Pending(pending.size, pending.count { it.isReady(readyAt) }, first)
    }

    override fun records(
        after: Long,
        limit: Int,
    ) = records.tailMap(after + 1).values.take(limit)

    override fun saveScan(
        items: List<BackupRecord>,
        gone: Collection<Long>,
        position: ScanPosition,
        readFrom: Map<Long, Long>,
    ) {
        // Read before anything is written: a record may move to an id another one leaves.
        val picks = items.map { item -> readFrom[item.mediaId]?.let { pickOf(it, item.pick) } ?: item.pick }
        gone.forEach(records::remove)
        items.forEachIndexed { i, item -> records[item.mediaId] = ruledByNow(item.copy(pick = picks[i])) }
        this.position = position
    }

    override fun remove(mediaIds: Collection<Long>) {
        mediaIds.forEach(records::remove)
    }

    override fun inState(
        state: BackupState,
        after: RecordCursor?,
        limit: Int,
    ): List<BackupRecord> {
        val order = compareByDescending<BackupRecord> { it.media.takenMillis }.thenBy { it.mediaId }
        return records.values
            .filter { it.state == state }
            .sortedWith(order)
            .filter {
                after == null ||
                    it.media.takenMillis < after.takenMillis ||
                    (it.media.takenMillis == after.takenMillis && it.mediaId > after.mediaId)
            }.take(limit)
    }

    override fun save(record: BackupRecord) {
        val stored = readFrom(record) ?: return
        records[record.mediaId] = ruledByNow(record.copy(pick = stored.pick))
    }

    override fun saveAnswered(record: BackupRecord) {
        val stored = readFrom(record) ?: return
        val pick = if (record.pick == Pick.ANYWAY && stored.pick == Pick.ANYWAY) Pick.ALWAYS else stored.pick
        records[record.mediaId] = ruledByNow(record.copy(pick = pick))
    }

    /** The stored record [record] was read from, if it is still there and of the same file. */
    private fun readFrom(record: BackupRecord) =
        records[record.mediaId]?.takeIf { it.media.generation == record.media.generation }

    /** The pick stored under [id], or [otherwise] if nothing is. */
    private fun pickOf(
        id: Long,
        otherwise: Pick?,
    ) = records[id].let { if (it != null) it.pick else otherwise }

    override fun setPick(
        mediaIds: Collection<Long>,
        pick: Pick?,
    ) {
        for (id in mediaIds) records[id]?.let { records[id] = ruledByNow(it.copy(pick = pick)) }
    }

    override fun rules(): Map<Long, FolderRule> = HashMap(rules)

    override fun defaultRule() = default

    private var videos = true

    override fun videos() = videos

    override fun setVideos(on: Boolean) {
        videos = on
        for (record in records.values.toList()) records[record.mediaId] = ruledByNow(record)
    }

    /** Sets a rule and leaves the records as they are, as one set before they were stored would have. */
    fun saveRule(
        folderId: Long?,
        rule: FolderRule,
    ) {
        if (folderId == null) default = rule else rules[folderId] = rule
    }

    override fun setRule(
        folderId: Long?,
        rule: FolderRule,
    ) {
        if (folderId == null) {
            val ruled = rules.keys
            records.values
                .map { it.media.folderId }
                .distinct()
                .filter { it !in ruled }
                .forEach { rules[it] = default }
        }
        saveRule(folderId, rule)
        for (record in records.values.toList()) {
            if (folderId != null && record.media.folderId != folderId) continue
            records[record.mediaId] = ruledByNow(record)
        }
    }

    override var server: String? = null

    override fun retryFailed(recent: LongRange) {
        for (record in records.values.toList()) {
            if (record.state == BackupState.FAILED && record.failedAt !in recent) {
                save(record.copy(state = BackupState.PENDING, attempts = 0, failedAt = null))
            }
        }
    }

    override fun requeueSent() {
        for (record in records.values.toList()) {
            if (record.state != BackupState.UPLOADED) continue
            val again = ruledByNow(record.copy(state = BackupState.PENDING))
            if (again.state == BackupState.PENDING) records[record.mediaId] = again
        }
    }

    override var blockedCheckedAt: Long? = null
}
