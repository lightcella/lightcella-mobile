package com.lightcella.app.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.core.database.sqlite.transaction
import com.lightcella.app.LightcellaApp
import com.lightcella.core.BackupRecord
import com.lightcella.core.BackupState
import com.lightcella.core.BackupStore
import com.lightcella.core.FolderRule
import com.lightcella.core.Pending
import com.lightcella.core.Pick
import com.lightcella.core.RecordCursor
import com.lightcella.core.ScanPosition
import com.lightcella.core.ScannedMedia
import com.lightcella.core.ruledBy

/** The [BackupStore] in SQLite. One instance per process ([LightcellaApp.store]); SQLite serialises the writes. */
class BackupDatabase(
    context: Context,
) : SQLiteOpenHelper(context, "backup.db", null, 5),
    BackupStore {
    init {
        // The worker writes while the screens read.
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE records (
                media_id INTEGER PRIMARY KEY, volume TEXT NOT NULL, folder_id INTEGER NOT NULL, folder_name TEXT,
                folder_path TEXT,
                video INTEGER NOT NULL, name TEXT NOT NULL, mtime INTEGER NOT NULL, taken INTEGER NOT NULL,
                generation INTEGER NOT NULL, scanned_size INTEGER NOT NULL, first_seen INTEGER NOT NULL,
                state INTEGER NOT NULL, content_hash TEXT, size INTEGER, session_id TEXT, photo_id INTEGER,
                error TEXT, attempts INTEGER NOT NULL, failed_at INTEGER, pick INTEGER)""",
        )
        db.execSQL("CREATE INDEX records_order ON records (state, taken DESC, media_id)")
        // A folder's items newest first, for its screen and its cover.
        db.execSQL("CREATE INDEX records_folder ON records (folder_id, taken DESC, media_id)")
        db.execSQL("CREATE TABLE rules (folder_id INTEGER PRIMARY KEY, kind INTEGER NOT NULL, value INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE settings (key TEXT PRIMARY KEY, value TEXT)")
    }

    override fun onUpgrade(
        db: SQLiteDatabase,
        oldVersion: Int,
        newVersion: Int,
    ) {
        // The columns first: the steps after them read whole records.
        // Filled by the next full listing, once a day.
        if (oldVersion < 2) db.execSQL("ALTER TABLE records ADD COLUMN folder_path TEXT")
        if (oldVersion < 5) {
            db.execSQL("ALTER TABLE records ADD COLUMN pick INTEGER")
            db.execSQL("DROP INDEX records_folder")
            db.execSQL("CREATE INDEX records_folder ON records (folder_id, taken DESC, media_id)")
        }
        // Versions before 3 could leave records waiting in folders turned off during a run: put them right once.
        if (oldVersion < 3) applyRules(db)
        // The folder paths of version 2 come with a full listing, which may be a day away: the next one is full.
        if (oldVersion < 4) db.execSQL("UPDATE settings SET value = '0' WHERE key = 'scan_full_at'")
    }

    /** Every record that waits, failed or is left out, in [folderId] or in every folder, as the rules have it now. */
    private fun applyRules(
        db: SQLiteDatabase,
        folderId: Long? = null,
    ) {
        val rules = rules(db)
        val default = defaultRule(db)
        val videos = videos(db)
        val states =
            listOf(BackupState.PENDING, BackupState.EXCLUDED, BackupState.FAILED).map { it.code.toString() }
        // Only what changes is held: the records of a large library would not fit in memory.
        val changed =
            db
                .query(
                    "records",
                    null,
                    if (folderId == null) "state IN (?, ?, ?)" else "folder_id = ? AND state IN (?, ?, ?)",
                    (listOfNotNull(folderId?.toString()) + states).toTypedArray(),
                    null,
                    null,
                    null,
                ).use { c ->
                    buildList {
                        while (c.moveToNext()) {
                            val record = record(c)
                            val state = record.ruledBy(rules[record.media.folderId] ?: default, videos).state
                            if (state != record.state) add(record.mediaId to state)
                        }
                    }
                }
        for ((mediaId, state) in changed) {
            db.update(
                "records",
                ContentValues().apply { put("state", state.code) },
                "media_id = ?",
                arrayOf(mediaId.toString()),
            )
        }
    }

    override fun scanPosition(): ScanPosition? {
        // In one read, so a reset on another thread cannot leave half of it.
        val values =
            readableDatabase
                .rawQuery(
                    "SELECT key, value FROM settings WHERE key IN ('scan_index', 'scan_generation', 'scan_full_at')",
                    null,
                ).use { c -> buildMap { while (c.moveToNext()) put(c.getString(0), c.getString(1)) } }
        val version = values["scan_index"] ?: return null
        val generation = values["scan_generation"]?.toLong() ?: return null
        val fullAt = values["scan_full_at"]?.toLong() ?: return null
        return ScanPosition(version, generation, fullAt)
    }

    override fun find(mediaId: Long): BackupRecord? = query("media_id = ?", arrayOf(mediaId.toString())).firstOrNull()

    override fun count(state: BackupState): Int =
        readableDatabase
            .rawQuery("SELECT COUNT(*) FROM records WHERE state = ?", arrayOf(state.code.toString()))
            .use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    // The cutoffs are bound as text, which an expression (unlike a column) does not turn into a number to compare.
    override fun pending(
        readyAt: Long,
        seenAfter: Long,
    ): Pending =
        readableDatabase
            .rawQuery(
                """SELECT COUNT(*), SUM(CASE WHEN waitable AND waits_from > CAST(?1 AS INTEGER) THEN 0 ELSE 1 END),
                   MIN(CASE WHEN waitable AND (waits_from > CAST(?1 AS INTEGER) OR first_seen > CAST(?2 AS INTEGER))
                       THEN waits_from END)
                   FROM (SELECT MIN(mtime, first_seen) AS waits_from, first_seen,
                       content_hash IS NULL AND session_id IS NULL AND pick IS NULL AS waitable
                       FROM records WHERE state = ?3)""",
                arrayOf(readyAt.toString(), seenAfter.toString(), BackupState.PENDING.code.toString()),
            ).use { c ->
                c.moveToFirst()
                Pending(c.getInt(0), c.getInt(1), if (c.isNull(2)) null else c.getLong(2))
            }

    override fun records(
        after: Long,
        limit: Int,
    ): List<BackupRecord> =
        readableDatabase
            .query("records", null, "media_id > ?", arrayOf(after.toString()), null, null, "media_id", limit.toString())
            .use { c -> buildList { while (c.moveToNext()) add(record(c)) } }

    override fun saveScan(
        items: List<BackupRecord>,
        gone: Collection<Long>,
        position: ScanPosition,
        readFrom: Map<Long, Long>,
    ) {
        val db = writableDatabase
        db.transaction {
            // The rules and picks as they are now, in the same transaction: one changed since the scan read is kept.
            val rules = rules(db)
            val default = defaultRule(db)
            val videos = videos(db)
            // Read before anything is written: a record may move to an id another one leaves.
            val picks = items.map { item -> readFrom[item.mediaId]?.let { pickOf(db, it, item.pick) } ?: item.pick }
            for (id in gone) delete("records", "media_id = ?", arrayOf(id.toString()))
            items.forEachIndexed { i, item ->
                insertWithOnConflict(
                    "records",
                    null,
                    values(item.copy(pick = picks[i]).ruledBy(rules[item.media.folderId] ?: default, videos)),
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
            }
            put(db, "scan_index", position.indexVersion)
            put(db, "scan_generation", position.generation.toString())
            put(db, "scan_full_at", position.fullScanAt.toString())
        }
    }

    override fun remove(mediaIds: Collection<Long>) {
        writableDatabase.transaction {
            mediaIds.chunked(IDS_PER_STATEMENT).forEach { chunk ->
                delete(
                    "records",
                    "media_id IN (${chunk.joinToString { "?" }})",
                    chunk.map { it.toString() }.toTypedArray(),
                )
            }
        }
    }

    override fun inState(
        state: BackupState,
        after: RecordCursor?,
        limit: Int,
    ): List<BackupRecord> =
        if (after == null) {
            query("state = ?", arrayOf(state.code.toString()), limit)
        } else {
            val (taken, id) = after.takenMillis.toString() to after.mediaId.toString()
            query(
                "state = ? AND (taken < ? OR (taken = ? AND media_id > ?))",
                arrayOf(state.code.toString(), taken, taken, id),
                limit,
            )
        }

    override fun save(record: BackupRecord) {
        val db = writableDatabase
        // Reading the rule and writing in one transaction: a rule set in between cannot be undone.
        db.transaction {
            val stored = readFrom(db, record) ?: return@transaction
            val ruled =
                record
                    .copy(pick = stored.pick)
                    .ruledBy(rules(db)[record.media.folderId] ?: defaultRule(db), videos(db))
            insertWithOnConflict("records", null, values(ruled), SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    private class Stored(
        val pick: Pick?,
    )

    /** The stored record [record] was read from, if it is still there and of the same file. */
    private fun readFrom(
        db: SQLiteDatabase,
        record: BackupRecord,
    ): Stored? =
        db
            .rawQuery(
                "SELECT pick FROM records WHERE media_id = ? AND generation = ?",
                arrayOf(record.mediaId.toString(), record.media.generation.toString()),
            ).use { c ->
                when {
                    !c.moveToFirst() -> null
                    c.isNull(0) -> Stored(null)
                    else -> Stored(Pick.of(c.getInt(0)))
                }
            }

    /** The pick stored under [mediaId], or [otherwise] if there is no record under it. */
    private fun pickOf(
        db: SQLiteDatabase,
        mediaId: Long,
        otherwise: Pick?,
    ): Pick? =
        db.rawQuery("SELECT pick FROM records WHERE media_id = ?", arrayOf(mediaId.toString())).use { c ->
            when {
                !c.moveToFirst() -> otherwise
                c.isNull(0) -> null
                else -> Pick.of(c.getInt(0))
            }
        }

    override fun saveAnswered(record: BackupRecord) {
        val db = writableDatabase
        db.transaction {
            val stored = readFrom(db, record) ?: return@transaction
            val pick = if (record.pick == Pick.ANYWAY && stored.pick == Pick.ANYWAY) Pick.ALWAYS else stored.pick
            val ruled =
                record.copy(pick = pick).ruledBy(rules(db)[record.media.folderId] ?: defaultRule(db), videos(db))
            insertWithOnConflict("records", null, values(ruled), SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    override fun setPick(
        mediaIds: Collection<Long>,
        pick: Pick?,
    ) {
        val db = writableDatabase
        db.transaction {
            val rules = rules(db)
            val default = defaultRule(db)
            val videos = videos(db)
            // In chunks: SQLite takes up to 999 parameters before 3.32 (Android 10 and below).
            for (chunk in mediaIds.chunked(IDS_PER_STATEMENT)) {
                val marks = chunk.joinToString(",") { "?" }
                val records =
                    db
                        .query(
                            "records",
                            null,
                            "media_id IN ($marks)",
                            chunk.map(Long::toString).toTypedArray(),
                            null,
                            null,
                            null,
                        ).use { c -> buildList { while (c.moveToNext()) add(record(c)) } }
                for (record in records) {
                    val ruled = record.copy(pick = pick).ruledBy(rules[record.media.folderId] ?: default, videos)
                    insertWithOnConflict("records", null, values(ruled), SQLiteDatabase.CONFLICT_REPLACE)
                }
            }
        }
    }

    override fun rules(): Map<Long, FolderRule> = rules(readableDatabase)

    private fun rules(db: SQLiteDatabase): Map<Long, FolderRule> =
        db.rawQuery("SELECT folder_id, kind, value FROM rules", null).use { c ->
            buildMap { while (c.moveToNext()) put(c.getLong(0), rule(c.getInt(1), c.getLong(2))) }
        }

    override fun defaultRule(): FolderRule = defaultRule(readableDatabase)

    private fun defaultRule(db: SQLiteDatabase): FolderRule =
        db
            .rawQuery("SELECT value FROM settings WHERE key = 'default_rule'", null)
            .use { c -> if (c.moveToFirst()) c.getString(0) else null }
            ?.split(' ')
            ?.let { rule(it[0].toInt(), it[1].toLong()) } ?: FolderRule.Off

    override fun videos(): Boolean = videos(readableDatabase)

    private fun videos(db: SQLiteDatabase): Boolean =
        db.rawQuery("SELECT value FROM settings WHERE key = 'videos'", null).use { c ->
            !c.moveToFirst() || c.getString(0) != "0"
        }

    override fun setVideos(on: Boolean) {
        val db = writableDatabase
        db.transaction {
            put(db, "videos", if (on) "1" else "0")
            applyRules(db)
        }
    }

    private fun saveRule(
        folderId: Long?,
        rule: FolderRule,
    ) {
        val (kind, value) = encode(rule)
        if (folderId == null) {
            put(writableDatabase, "default_rule", "$kind $value")
        } else {
            val row =
                ContentValues().apply {
                    put("folder_id", folderId)
                    put("kind", kind)
                    put("value", value)
                }
            writableDatabase.insertWithOnConflict("rules", null, row, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    /** One transaction for the whole folder: row by row, a large library takes minutes on an old phone. */
    override fun setRule(
        folderId: Long?,
        rule: FolderRule,
    ) {
        val db = writableDatabase
        db.transaction {
            // The rule of folders made later: the folders already there keep theirs, written down for them first.
            if (folderId == null) {
                val (kind, value) = encode(defaultRule(db))
                db.execSQL(
                    """INSERT INTO rules (folder_id, kind, value)
                       SELECT DISTINCT folder_id, ?, ? FROM records WHERE folder_id NOT IN (SELECT folder_id FROM rules)""",
                    arrayOf<Any>(kind, value),
                )
            }
            saveRule(folderId, rule)
            // The rule of folders made later changes no record: every folder there has a rule of its own now.
            if (folderId != null) applyRules(db, folderId)
        }
    }

    override var server: String?
        get() = setting("server")
        set(value) = put(writableDatabase, "server", value)

    override fun retryFailed(recent: LongRange) {
        val row =
            ContentValues().apply {
                put("state", BackupState.PENDING.code)
                put("attempts", 0)
                putNull("failed_at")
            }
        writableDatabase.update(
            "records",
            row,
            "state = ? AND (failed_at IS NULL OR failed_at < ? OR failed_at > ?)",
            arrayOf(BackupState.FAILED.code.toString(), recent.first.toString(), recent.last.toString()),
        )
    }

    override fun requeueSent() {
        val db = writableDatabase
        // One transaction, as when every row was read at once: either all of what the rules take in is requeued, or none.
        // Only rows already read are updated, so the batches that follow are the same as without it. The rules are read
        // inside it, as saveScan does: one changed meanwhile is not applied to rows it has not been read for.
        db.transaction {
            val rules = rules(db)
            val default = defaultRule(db)
            val videos = videos(db)
            var after = 0L
            while (true) {
                val sent =
                    db
                        .query(
                            "records",
                            null,
                            "state = ? AND media_id > ?",
                            arrayOf(BackupState.UPLOADED.code.toString(), after.toString()),
                            null,
                            null,
                            "media_id",
                            IDS_PER_STATEMENT.toString(),
                        ).use { c -> buildList { while (c.moveToNext()) add(record(c)) } }
                if (sent.isEmpty()) break
                after = sent.last().mediaId
                // What the rules now leave out stays as it is: the server has it, and nothing asks about it.
                val again =
                    sent.filter {
                        it
                            .copy(
                                state = BackupState.PENDING,
                            ).ruledBy(rules[it.media.folderId] ?: default, videos)
                            .state ==
                            BackupState.PENDING
                    }
                if (again.isEmpty()) continue
                execSQL(
                    "UPDATE records SET state = ? WHERE state = ? AND media_id IN (${again.joinToString { "?" }})",
                    (listOf<Any>(BackupState.PENDING.code, BackupState.UPLOADED.code) + again.map { it.mediaId })
                        .toTypedArray(),
                )
            }
        }
    }

    override var blockedCheckedAt: Long?
        get() = setting("blocked_checked_at")?.toLong()
        set(value) = put(writableDatabase, "blocked_checked_at", value?.toString())

    /** How many records are in each state. */
    fun counts(): Map<BackupState, Int> =
        readableDatabase.rawQuery("SELECT state, COUNT(*) FROM records GROUP BY state", null).use { c ->
            buildMap { while (c.moveToNext()) put(BackupState.of(c.getInt(0)), c.getInt(1)) }
        }

    /** The records not backed up, and why: failed, blocked, or waiting with an error. */
    fun notBackedUp(limit: Int): List<BackupRecord> = query(NOT_BACKED_UP, notBackedUpArgs, limit)

    /** How many [notBackedUp] would list without a limit. */
    fun notBackedUpCount(): Int =
        readableDatabase
            .rawQuery("SELECT COUNT(*) FROM records WHERE $NOT_BACKED_UP", notBackedUpArgs)
            .use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    fun folders(): List<Folder> =
        readableDatabase
            .rawQuery(
                """SELECT f.*, latest.media_id, latest.volume, latest.video, latest.generation FROM
                     (SELECT folder_id, MAX(folder_name), MAX(folder_path), MAX(volume), COUNT(*) AS n,
                        SUM(state = ?), SUM(state != ?), SUM(scanned_size), SUM(CASE WHEN state != ? THEN scanned_size ELSE 0 END),
                        (SELECT media_id FROM records r WHERE r.folder_id = records.folder_id
                         ORDER BY taken DESC, media_id LIMIT 1) AS latest_id
                      FROM records GROUP BY folder_id) f
                   JOIN records latest ON latest.media_id = f.latest_id
                   ORDER BY f.n DESC""",
                arrayOf(
                    BackupState.UPLOADED.code.toString(),
                    BackupState.EXCLUDED.code.toString(),
                    BackupState.EXCLUDED.code.toString(),
                ),
            ).use { c ->
                buildList {
                    while (c.moveToNext()) {
                        add(
                            Folder(
                                id = c.getLong(0),
                                name = c.getString(1) ?: "",
                                path = c.getString(2) ?: "",
                                removable = c.getString(3) !in PRIMARY_VOLUMES,
                                items = c.getInt(4),
                                backedUp = c.getInt(5),
                                included = c.getInt(6),
                                bytes = c.getLong(7),
                                includedBytes = c.getLong(8),
                                cover = thumbnail(c, 10),
                            ),
                        )
                    }
                }
            }

    /** [limit] items of [folderId] from the [offset]th, newest first, and how many it has in all. */
    fun folderPage(
        folderId: Long,
        offset: Int,
        limit: Int,
    ): FolderPage =
        // One snapshot: the total and the window cannot disagree.
        readableDatabase.transaction(exclusive = false) {
            val total =
                rawQuery("SELECT COUNT(*) FROM records WHERE folder_id = ?", arrayOf(folderId.toString())).use { c ->
                    if (c.moveToFirst()) c.getInt(0) else 0
                }
            val items =
                rawQuery(
                    """SELECT media_id, volume, video, generation, taken, state, pick FROM records
                       WHERE folder_id = ? ORDER BY taken DESC, media_id LIMIT ? OFFSET ?""",
                    arrayOf(folderId.toString(), limit.toString(), offset.toString()),
                ).use { c ->
                    buildList {
                        while (c.moveToNext()) {
                            add(
                                FolderItem(
                                    id = c.getLong(0),
                                    thumbnail = thumbnail(c, 0),
                                    takenMillis = c.getLong(4),
                                    state = BackupState.of(c.getInt(5)),
                                    pick = if (c.isNull(6)) null else Pick.of(c.getInt(6)),
                                ),
                            )
                        }
                    }
                }
            FolderPage(total, items)
        }

    /** How many items of [folderId] wait, failed or were picked by hand. */
    fun folderCounts(folderId: Long): FolderCounts =
        readableDatabase
            .rawQuery(
                """SELECT COALESCE(SUM(state = ?), 0), COALESCE(SUM(state = ?), 0), COALESCE(SUM(pick IS NOT NULL), 0)
                   FROM records WHERE folder_id = ?""",
                arrayOf(BackupState.PENDING.code.toString(), BackupState.FAILED.code.toString(), folderId.toString()),
            ).use { c ->
                if (c.moveToFirst()) FolderCounts(c.getInt(0), c.getInt(1), c.getInt(2)) else FolderCounts(0, 0, 0)
            }

    /**
     * The ids of the items of [folderId] from [a] to [b], both included, in the order of [folderPage] and whichever
     * comes first; none if either is not in the folder.
     */
    fun folderIdsBetween(
        folderId: Long,
        a: Long,
        b: Long,
        /** Cancelled when the answer is not wanted any more: the query stops, with an [OperationCanceledException]. */
        cancel: CancellationSignal? = null,
    ): Set<Long> =
        // One snapshot: the ends and the range between them cannot disagree.
        readableDatabase.transaction(exclusive = false) {
            val db = this
            val (first, last) =
                listOf(a, b)
                    .map { takenOf(db, folderId, it) ?: return@transaction emptySet() }
                    .zip(listOf(a, b))
                    .sortedWith(compareByDescending<Pair<Long, Long>> { it.first }.thenBy { it.second })
            val (firstTaken, firstId) = first
            val (lastTaken, lastId) = last
            rawQuery(
                """SELECT media_id FROM records WHERE folder_id = ?
                   AND (taken < ? OR (taken = ? AND media_id >= ?))
                   AND (taken > ? OR (taken = ? AND media_id <= ?))""",
                arrayOf(folderId, firstTaken, firstTaken, firstId, lastTaken, lastTaken, lastId)
                    .map { it.toString() }
                    .toTypedArray(),
                cancel,
            ).use { c -> buildSet { while (c.moveToNext()) add(c.getLong(0)) } }
        }

    private fun takenOf(
        db: SQLiteDatabase,
        folderId: Long,
        mediaId: Long,
    ): Long? =
        db
            .rawQuery(
                "SELECT taken FROM records WHERE folder_id = ? AND media_id = ?",
                arrayOf(folderId.toString(), mediaId.toString()),
            ).use { c -> if (c.moveToFirst()) c.getLong(0) else null }

    /** What the selection [ids] says of [folderId]: which were deleted in the web app, if one is picked, which are gone. */
    fun selectionFacts(
        folderId: Long,
        ids: Collection<Long>,
    ): SelectionFacts {
        val db = readableDatabase
        val blocked = ArrayList<Long>()
        val present = HashSet<Long>()
        var picked = false
        // One snapshot, as the chunks are one question.
        db.transaction(exclusive = false) {
            for (chunk in ids.chunked(IDS_PER_STATEMENT)) {
                val marks = chunk.joinToString { "?" }
                rawQuery(
                    "SELECT media_id, state, pick FROM records WHERE folder_id = ? AND media_id IN ($marks)",
                    (listOf(folderId) + chunk).map { it.toString() }.toTypedArray(),
                ).use { c ->
                    while (c.moveToNext()) {
                        present += c.getLong(0)
                        if (BackupState.of(c.getInt(1)) == BackupState.BLOCKED) blocked += c.getLong(0)
                        if (!c.isNull(2)) picked = true
                    }
                }
            }
        }
        return SelectionFacts(blocked, picked, ids.toSet() - present)
    }

    /** The thumbnail of the item whose media id, volume, video flag and generation start at column [from]. */
    private fun thumbnail(
        c: Cursor,
        from: Int,
    ): Thumbnail {
        val video = c.getInt(from + 2) != 0
        return Thumbnail(MediaScanner.uriOf(c.getString(from + 1), video, c.getLong(from)), video, c.getLong(from + 3))
    }

    /**
     * Forgets what the server said, so that the next one, or the same, is asked about every item again. The records
     * stay: *From now on* needs when each was first seen, and the picks are the user's choices, as the rules are.
     */
    fun forgetServer() {
        val db = writableDatabase
        db.transaction {
            val answers = listOf("session_id", "photo_id", "error", "failed_at")
            val none =
                ContentValues().apply {
                    put("attempts", 0)
                    answers.forEach(::putNull)
                }
            // Only the rows with something to forget: a large library takes seconds to write, and connecting again
            // comes here twice.
            update("records", none, answers.joinToString(" OR ", "attempts != 0 OR ") { "$it IS NOT NULL" }, null)
            val answered =
                update(
                    "records",
                    ContentValues().apply { put("state", BackupState.PENDING.code) },
                    "state IN (?, ?, ?)",
                    arrayOf(BackupState.UPLOADED, BackupState.BLOCKED, BackupState.FAILED)
                        .map { it.code.toString() }
                        .toTypedArray(),
                )
            delete("settings", "key IN ('server', 'blocked_checked_at')", null)
            // The others are as the rules have them already.
            if (answered > 0) applyRules(db)
        }
    }

    /** Back to no folder chosen, videos included and nothing picked by hand. */
    fun forgetChoices() {
        val db = writableDatabase
        db.transaction {
            delete("rules", null, null)
            delete("settings", "key IN ('default_rule', 'videos')", null)
            update("records", ContentValues().apply { putNull("pick") }, "pick IS NOT NULL", null)
            applyRules(db)
        }
    }

    /** Whether an item was picked by hand. Reads every record when none was: not for each refresh. */
    fun hasPicks(): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM records WHERE pick IS NOT NULL LIMIT 1", null).use { it.moveToFirst() }

    private fun setting(key: String): String? =
        readableDatabase.rawQuery("SELECT value FROM settings WHERE key = ?", arrayOf(key)).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    private fun put(
        db: SQLiteDatabase,
        key: String,
        value: String?,
    ) {
        if (value == null) {
            db.delete("settings", "key = ?", arrayOf(key))
        } else {
            val row =
                ContentValues().apply {
                    put("key", key)
                    put("value", value)
                }
            db.insertWithOnConflict("settings", null, row, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    private fun query(
        where: String?,
        args: Array<String>?,
        limit: Int? = null,
    ): List<BackupRecord> =
        readableDatabase
            .query("records", null, where, args, null, null, "taken DESC, media_id", limit?.toString())
            .use { c -> buildList { while (c.moveToNext()) add(record(c)) } }

    private fun record(c: Cursor): BackupRecord {
        fun long(name: String) = c.getLong(c.getColumnIndexOrThrow(name))

        fun text(name: String) = c.getColumnIndexOrThrow(name).let { if (c.isNull(it)) null else c.getString(it) }

        fun nullableLong(name: String) = c.getColumnIndexOrThrow(name).let { if (c.isNull(it)) null else c.getLong(it) }
        val media =
            ScannedMedia(
                mediaId = long("media_id"),
                volume = text("volume")!!,
                folderId = long("folder_id"),
                folderName = text("folder_name"),
                video = long("video") != 0L,
                name = text("name")!!,
                mtimeSeconds = long("mtime"),
                takenMillis = long("taken"),
                generation = long("generation"),
                scannedSize = long("scanned_size"),
                folderPath = text("folder_path"),
            )
        return BackupRecord(
            media = media,
            firstSeenAt = long("first_seen"),
            state = BackupState.of(long("state").toInt()),
            contentHash = text("content_hash"),
            size = nullableLong("size"),
            sessionId = text("session_id"),
            photoId = nullableLong("photo_id"),
            error = text("error"),
            attempts = long("attempts").toInt(),
            failedAt = nullableLong("failed_at"),
            pick = nullableLong("pick")?.let { Pick.of(it.toInt()) },
        )
    }

    private fun values(r: BackupRecord) =
        ContentValues().apply {
            put("media_id", r.mediaId)
            put("volume", r.media.volume)
            put("folder_id", r.media.folderId)
            put("folder_name", r.media.folderName)
            put("folder_path", r.media.folderPath)
            put("video", if (r.media.video) 1 else 0)
            put("name", r.media.name)
            put("mtime", r.media.mtimeSeconds)
            put("taken", r.media.takenMillis)
            put("generation", r.media.generation)
            put("scanned_size", r.media.scannedSize)
            put("first_seen", r.firstSeenAt)
            put("state", r.state.code)
            put("content_hash", r.contentHash)
            put("size", r.size)
            put("session_id", r.sessionId)
            put("photo_id", r.photoId)
            put("error", r.error)
            put("attempts", r.attempts)
            put("failed_at", r.failedAt)
            put("pick", r.pick?.code)
        }

    private fun rule(
        kind: Int,
        value: Long,
    ): FolderRule =
        when (kind) {
            1 -> FolderRule.FromNow(value)
            2 -> FolderRule.Since(value)
            3 -> FolderRule.Everything
            else -> FolderRule.Off
        }

    private fun encode(rule: FolderRule): Pair<Int, Long> =
        when (rule) {
            FolderRule.Off -> 0 to 0L
            is FolderRule.FromNow -> 1 to rule.setAt
            is FolderRule.Since -> 2 to rule.sinceMillis
            FolderRule.Everything -> 3 to 0L
        }

    private companion object {
        /** SQLite takes 999 variables in a statement. */
        const val IDS_PER_STATEMENT = 500

        /** Failed, deleted in the web app, or waiting after a try that did not get it there. */
        const val NOT_BACKED_UP = "state IN (?, ?) OR (state = ? AND error IS NOT NULL)"
        val notBackedUpArgs =
            arrayOf(
                BackupState.FAILED,
                BackupState.BLOCKED,
                BackupState.PENDING,
            ).map { it.code.toString() }.toTypedArray()

        /** The phone's own storage: "external_primary" on Android 10+, "external" before. */
        val PRIMARY_VOLUMES = setOf("external_primary", MediaScanner.LEGACY_VOLUME)
    }
}
