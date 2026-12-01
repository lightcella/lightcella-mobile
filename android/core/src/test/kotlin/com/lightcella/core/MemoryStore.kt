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

    override fun all(): Map<Long, BackupRecord> = HashMap(records)

    override fun saveScan(
        items: List<BackupRecord>,
        gone: Collection<Long>,
        position: ScanPosition,
    ) {
        gone.forEach(records::remove)
        items.forEach(::save)
        this.position = position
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
        records[record.mediaId] = ruledByNow(record)
    }

    override fun rules(): Map<Long, FolderRule> = HashMap(rules)

    override fun defaultRule() = default

    override fun saveRule(
        folderId: Long?,
        rule: FolderRule,
    ) {
        if (folderId == null) default = rule else rules[folderId] = rule
    }

    override var server: String? = null

    override fun retryFailed(recent: LongRange) {
        for (record in records.values.toList()) {
            if (record.state == BackupState.FAILED && record.failedAt !in recent) {
                save(record.copy(state = BackupState.PENDING, attempts = 0, failedAt = null))
            }
        }
    }

    override var blockedCheckedAt: Long? = null
}
