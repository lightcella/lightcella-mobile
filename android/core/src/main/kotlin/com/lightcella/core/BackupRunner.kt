package com.lightcella.core

import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CancellationException

/**
 * Sends what is pending in the store, newest first: hashes each item, asks the server which hashes it lacks, and
 * uploads those, resuming a file that was interrupted. No file is ever deleted on either side.
 *
 * A file that cannot be read, or that the server will not take while it goes on answering, is left pending and the
 * run goes on with the next one; after [MAX_ATTEMPTS] such runs it is FAILED. [SYSTEMIC_REFUSALS] files refused one
 * after the other are not about those files (a proxy that takes no upload, a server that cannot store any): the run
 * ends there and none of them is counted. Unless each of them failed its last try too: then they are counted and the
 * run goes on, so that files refused for themselves cannot hold up the older ones run after run.
 */
class BackupRunner(
    private val store: BackupStore,
    private val media: MediaReader,
    private val client: UploadClient,
    /** Changes when the server address or the device password does. */
    private val credentialsId: String,
    /** Seconds since the epoch. */
    private val clock: () -> Long,
    /** Asked before each file and while one is hashed. Give [client] the same one. */
    private val shouldStop: () -> Boolean,
    /** Files waiting to be sent are sent before the next one is hashed once they add up to this many bytes. */
    private val sendAfterBytes: Long = 256L shl 20,
    /** What was modified up to this time, in seconds since the epoch, is sent; the rest still waits. */
    private val readyAt: Long = Long.MAX_VALUE,
    /** Told each time a file of this run is done with, sent or not. */
    private val onProgress: (Progress) -> Unit = {},
) {
    /** The files this run is done with, of those it found waiting. */
    data class Progress(
        val done: Int,
        val total: Int,
    )

    private var progress: Progress? = null

    /** Refused since the last file the server took, and not counted against the file yet. */
    private val refusedInARow = mutableListOf<Refused>()

    private class Refused(
        val record: BackupRecord,
        val refusal: UploadException,
        val failedBefore: Boolean,
    )

    /**
     * Sends to the server [info] came from. [recheckBlocked], for a run the user asked for, asks about the BLOCKED
     * items now, not only once a day, and tries the FAILED ones again, not only after a week.
     *
     * Returns false when stopped before the end. A failure that ends the run is thrown: an [UploadException] about
     * the server or the account rather than one file, or an IOException when the server cannot be reached.
     */
    fun run(
        info: ServerInfo,
        recheckBlocked: Boolean = false,
    ): Boolean {
        refusedInARow.clear()
        val finished =
            try {
                retryFailed(info, recheckBlocked)
                recheckBlocked(info, recheckBlocked)
                sendPending(info)
            } catch (_: CancellationException) {
                false
            }
        // Refused at the end of a run, they were about those files. A stop leaves it unknown, as a run ended by a
        // refusal does.
        if (finished) countRefusals() else refusedInARow.clear()
        progress = null
        return finished
    }

    /** Stores [record]; once it is sent, refused for good or left out, it counts as done for [onProgress]. */
    private fun save(record: BackupRecord) {
        store.save(record)
        counted(record)
    }

    /** [record], with the server's answer to it: see [BackupStore.saveAnswered]. */
    private fun saveAnswered(record: BackupRecord) {
        store.saveAnswered(record)
        counted(record)
    }

    private fun counted(record: BackupRecord) {
        val now = progress ?: return
        if (record.state != BackupState.PENDING) {
            progress = now.copy(done = minOf(now.done + 1, now.total)).also(onProgress)
        }
    }

    private fun sendPending(info: ServerInfo): Boolean {
        progress = Progress(0, store.pending(readyAt).ready).also(onProgress)
        val rules = store.rules()
        val default = store.defaultRule()
        val videos = store.videos()
        var after: RecordCursor? = null
        // Each pending record is visited once per run, so a file that fails the same way every time cannot spin it.
        while (true) {
            val batch = store.inState(BackupState.PENDING, after, minOf(BATCH, info.checkMaxHashes))
            if (batch.isEmpty()) return true
            after = batch.last().let { RecordCursor(it.media.takenMillis, it.mediaId) }

            val hashed = mutableListOf<BackupRecord>()
            val offline = batch.map { it.media.volume }.distinct().filterNot(media::mounted)
            for (record in batch) {
                if (shouldStop()) return false
                if (!record.isReady(readyAt) || record.media.volume in offline) continue
                // Rules decide at send time too: a record may be PENDING from before a rule changed.
                val ruled = record.ruledBy(rules[record.media.folderId] ?: default, videos)
                if (ruled.state != BackupState.PENDING) {
                    save(ruled)
                    continue
                }
                // A stop while a long file is hashed loses that hash only: what was ready before it has gone out.
                if (record.contentHash == null &&
                    hashed.sumOf { it.size!! } + record.media.scannedSize > sendAfterBytes
                ) {
                    send(hashed, info)
                    hashed.clear()
                }
                prepare(record, info)?.let(hashed::add)
            }
            send(hashed, info)
        }
    }

    private fun send(
        hashed: List<BackupRecord>,
        info: ServerInfo,
    ) {
        // A folder may have been turned off since these were read: what the store no longer has waiting stays. The pick
        // is the one of now too: one withdrawn while the batch was hashed is not sent.
        val waiting =
            hashed.mapNotNull { record ->
                store
                    .find(
                        record.mediaId,
                    )?.takeIf { it.state == BackupState.PENDING }
                    ?.let { record.copy(pick = it.pick) }
            }
        // A file with a session is part way to the server, which does not know its hash yet.
        val check = client.check(waiting.filter { it.sessionId == null }.mapNotNull { it.contentHash }, info)
        // The photo of each hash sent here: a copy of a file (in a second folder) is on the server once it is.
        val sent = HashMap<String, Long?>()
        for (record in waiting) {
            if (shouldStop()) throw CancellationException()
            when {
                record.contentHash in check.present -> {
                    saveAnswered(uploaded(record, photoId = null))
                }

                record.contentHash in sent -> {
                    saveAnswered(uploaded(record, sent[record.contentHash]))
                }

                record.contentHash in check.blocked && record.pick != Pick.ANYWAY -> {
                    save(blocked(record))
                }

                else -> {
                    upload(record, info)
                    store.find(record.mediaId)?.takeIf { it.state == BackupState.UPLOADED }?.let {
                        sent[record.contentHash!!] = it.photoId
                    }
                }
            }
        }
    }

    /**
     * Asks the server once a day, and when [force]d, whether it still refuses the BLOCKED items. The ones it no longer
     * refuses are PENDING again and go through the run like any other.
     */
    private fun recheckBlocked(
        info: ServerInfo,
        force: Boolean,
    ) {
        val now = clock()
        val last = store.blockedCheckedAt
        // A time that lies ahead is one from a clock that was wrong.
        if (!force && last != null && now - last in 0 until BLOCKED_RECHECK_SECONDS) return
        var after: RecordCursor? = null
        while (true) {
            val batch = store.inState(BackupState.BLOCKED, after, info.checkMaxHashes)
            if (batch.isEmpty()) break
            after = batch.last().let { RecordCursor(it.media.takenMillis, it.mediaId) }
            val stillBlocked = client.check(batch.mapNotNull { it.contentHash }, info).blocked
            batch
                .filter {
                    it.contentHash !in stillBlocked
                }.forEach { save(it.copy(state = BackupState.PENDING, error = null)) }
        }
        store.blockedCheckedAt = now
    }

    /**
     * What a file was refused for may not hold on another server version or with another password, so a change of
     * either gives every FAILED record a new try, as does a run the user asked for ([force]). Otherwise they get it
     * once a week.
     */
    private fun retryFailed(
        info: ServerInfo,
        force: Boolean,
    ) {
        val server = "${info.serverVersion} $credentialsId"
        val now = clock()
        val same = store.server == server && !force
        store.retryFailed(recent = if (same) now - RETRY_FAILED_SECONDS..now else LongRange.EMPTY)
        store.server = server
    }

    /** The record with its hash, or null when it cannot be sent now (and the store says why). */
    private fun prepare(
        record: BackupRecord,
        info: ServerInfo,
    ): BackupRecord? {
        if (!info.accepts(record.media.name)) return fail(record, FailReason.TYPE)
        // Before it is read: hashing a file that long can take a whole run.
        if (record.media.scannedSize > info.maxFileSize) return fail(record, FailReason.TOO_LARGE)
        val hashed = if (record.contentHash != null) record else hash(record) ?: return null
        return when {
            hashed.size == 0L -> fail(hashed, FailReason.EMPTY)
            hashed.size!! > info.maxFileSize -> fail(hashed, FailReason.TOO_LARGE)
            else -> hashed.also { if (it !== record) save(it) }
        }
    }

    private fun open(record: BackupRecord): InputStream = reading { MediaStream(media.open(record.media), shouldStop) }

    /** Null, with the try counted, when the item cannot be read. */
    private fun hash(record: BackupRecord): BackupRecord? =
        try {
            open(record).use { input ->
                val hash = ContentHash.of(input)
                record.copy(contentHash = hash, size = (input as MediaStream).count, sessionId = null)
            }
        } catch (e: MediaReadException) {
            skip(record, e)
            null
        }

    private fun upload(
        record: BackupRecord,
        info: ServerInfo,
        mismatched: Boolean = false,
    ) {
        val source =
            object : UploadSource {
                override val filename = record.media.name
                override val size = record.size!!
                override val contentHash = record.contentHash!!
                override val mtimeSeconds = record.media.mtimeSeconds
                override val deviceFolder = record.media.folderName
                override val allowBlocked = record.pick == Pick.ANYWAY

                override fun open() = open(record)
            }
        // With the session's id once there is one.
        var current = record
        try {
            val uploaded =
                client.upload(
                    source,
                    info,
                    record.sessionId?.let { StoredSession(it, source.contentHash) },
                    onSession = {
                        current =
                            record.copy(sessionId = it).also(::save)
                    },
                )
            saveAnswered(uploaded(record, uploaded.photoId))
            // The server takes uploads, so what it refused before this was about those files.
            countRefusals()
        } catch (e: MediaReadException) {
            // What the server has of it stays there to go on with.
            skip(current, e)
        } catch (_: SourceChangedException) {
            hash(record)?.let(::save)
        } catch (_: UploadException.HashMismatch) {
            // The file changed after it was hashed: sent again under its new hash on the next run. If it still hashes
            // the same here, the bytes may have been damaged on the way, so it is sent once more; a second mismatch
            // means client and server disagree about this file.
            val again = hash(record) ?: return
            when {
                again.contentHash != record.contentHash -> save(again)
                mismatched -> fail(record, FailReason.HASH_MISMATCH)
                else -> upload(again, info, mismatched = true)
            }
        } catch (_: UploadException.Blocked) {
            // About this file only, so it is neither a refusal that could end the run nor a failed try. Refused even
            // with the user's agreement, it is not sent again: the agreement was for this once.
            saveAnswered(blocked(record))
        } catch (_: UploadException.InProgress) {
            // The server has every byte and has not filed them, or another request is writing the session. It settles
            // the session within a day; the next run asks again.
        } catch (e: UploadException.ServerError) {
            refused(current, e)
        } catch (e: UploadException.Rejected) {
            // Not a verdict on the file: a proxy in front of the server answers 4xx too (413 above its own limit), and
            // what the server itself refuses a file for is known from its limits before anything is sent.
            refused(current, e)
        }
    }

    /**
     * The server answered and did not take the file. That is the file's fault only if the server still answers at all:
     * when it does not, asking ends the run with the file as it was. Otherwise the next try starts without the session,
     * unless the answer was a server error or a timeout, which may have come after the session was opened: the next
     * try asks for it by its id.
     */
    private fun refused(
        record: BackupRecord,
        refusal: UploadException,
    ) {
        client.connect()
        val keepSession =
            (refusal as? UploadException.ServerError)?.status in 500..599 ||
                (refusal as? UploadException.Rejected)?.status == 408
        val clean = record.copy(sessionId = record.sessionId.takeIf { keepSession }, error = refusal.message)
        save(clean)
        refusedInARow += Refused(clean, refusal, failedBefore = record.error != null)
        if (refusedInARow.size >= SYSTEMIC_REFUSALS) {
            if (refusedInARow.all { it.failedBefore }) return countRefusals()
            refusedInARow.clear()
            throw refusal
        }
    }

    private fun countRefusals() {
        refusedInARow.forEach { skip(it.record, it.refusal) }
        refusedInARow.clear()
    }

    private fun blocked(record: BackupRecord) =
        record.copy(state = BackupState.BLOCKED, sessionId = null, error = null, attempts = 0)

    private fun uploaded(
        record: BackupRecord,
        photoId: Long?,
    ) = record.copy(
        state = BackupState.UPLOADED,
        sessionId = null,
        photoId = photoId ?: record.photoId,
        error = null,
        attempts = 0,
    )

    /** Leaves the file for the next run, unless it has had [MAX_ATTEMPTS] of them. */
    private fun skip(
        record: BackupRecord,
        cause: Exception,
    ) {
        val attempts = record.attempts + 1
        if (attempts >=
            MAX_ATTEMPTS
        ) {
            fail(record, cause.message)
        } else {
            save(record.copy(error = cause.message, attempts = attempts))
        }
    }

    private fun fail(
        record: BackupRecord,
        error: String?,
    ): BackupRecord? {
        save(
            record.copy(state = BackupState.FAILED, sessionId = null, error = error, attempts = 0, failedAt = clock()),
        )
        return null
    }

    companion object {
        /** Runs in a row a file may fail to be read or sent before it is FAILED. */
        const val MAX_ATTEMPTS = 5
        private const val BATCH = 100
        private const val SYSTEMIC_REFUSALS = 3
        private const val BLOCKED_RECHECK_SECONDS = 24 * 3600L
        private const val RETRY_FAILED_SECONDS = 7 * 24 * 3600L
    }
}

private inline fun <T> reading(read: () -> T): T =
    try {
        read()
    } catch (e: Exception) {
        if (e is IOException || e is SecurityException ||
            e is UnsupportedOperationException
        ) {
            throw MediaReadException(e)
        } else {
            throw e
        }
    }

/** [input], with its failures told apart from the network's, its bytes counted, and a stop checked at each read. */
private class MediaStream(
    private val input: InputStream,
    private val shouldStop: () -> Boolean,
) : InputStream() {
    var count = 0L
        private set

    override fun read(): Int {
        val b = reading { input.read() }
        if (b >= 0) count++
        return b
    }

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (shouldStop()) throw CancellationException("Stopped while reading")
        val read = reading { input.read(buffer, offset, length) }
        if (read > 0) count += read
        return read
    }

    override fun skip(count: Long) = reading { input.skip(count) }

    override fun close() = reading { input.close() }
}
