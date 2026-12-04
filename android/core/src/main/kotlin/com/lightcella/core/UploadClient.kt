package com.lightcella.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.source
import java.io.IOException
import java.io.InputStream
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.UUID
import java.util.concurrent.CancellationException

/** A file to send. [size] and [contentHash] must describe the bytes [open] returns. */
interface UploadSource {
    val filename: String
    val size: Long
    val contentHash: String

    /** Seconds since the epoch; 0 when unknown. The server dates a file without EXIF by it. */
    val mtimeSeconds: Long

    /** The phone folder the file is in ("Camera"); null when unknown. */
    val deviceFolder: String?

    /** Sent although deleted in the web app with no upload again: the user agreed, for this file. */
    val allowBlocked: Boolean get() = false

    /** A new stream at the first byte. */
    fun open(): InputStream
}

/** The file no longer has the [UploadSource.size] bytes that were hashed. Nothing was completed with it. */
class SourceChangedException(
    source: UploadSource,
) : Exception("${source.filename} is no longer the ${source.size} bytes that were hashed")

/** An upload session from an earlier run, and the hash of the bytes it was opened for. */
class StoredSession(
    val id: String,
    val contentHash: String,
)

/**
 * [duplicate]: the account already had these bytes, so nothing new was stored. [photoId]: the server's photo, when it
 * said which.
 */
class Uploaded(
    val duplicate: Boolean,
    val photoId: Long?,
)

/** An answer from the server that is not a success. A failure to reach it is an [IOException] instead. */
sealed class UploadException(
    message: String,
) : Exception(message) {
    /** 401 from the server itself: the device password is wrong, expired or deleted, or the account is disabled. */
    class AuthRefused(
        message: String,
    ) : UploadException(message)

    /** 403 from the server itself: the account may not upload (a viewer). */
    class NotPermitted(
        message: String,
    ) : UploadException(message)

    /** Not a Lightcella server, or one whose upload API this client does not speak. */
    class UnsupportedServer(
        message: String,
    ) : UploadException(message)

    /** The server serves only API contracts newer than this app's: the app needs an update. */
    class AppBehind : UploadException("The server needs a newer app")

    /** The server serves only API contracts older than this app's: the server needs an update. */
    class ServerBehind : UploadException("The app needs a newer server")

    /** Still busy (503 with Retry-After, or 429) after the client's own waits. */
    class Busy : UploadException("Server busy")

    /** 507: no room on the server's disk. */
    class StorageFull(
        message: String,
    ) : UploadException(message)

    /** 409 `blocked`: the owner deleted this photo and chose not to have it uploaded again. About this file only. */
    class Blocked : UploadException("Blocked by the server")

    /** 422: the bytes that arrived hash to [serverHash], not to the hash sent with them. */
    class HashMismatch(
        val serverHash: String?,
    ) : UploadException("Content hash mismatch")

    /**
     * The account has nowhere to put uploads right now. [reason] is the server's code: `no_default`,
     * `target_missing`, `target_ineligible`, `target_disabled` or `uploads_paused`.
     */
    class DestinationUnavailable(
        val reason: String,
    ) : UploadException("Upload destination unavailable: $reason")

    /**
     * The server holds every byte of this file's session, or is still writing an earlier part of it, and has not
     * filed it yet. Sending it again now could store it twice; the next run asks again.
     */
    class InProgress : UploadException("The server has not finished with an earlier send of this file")

    /** Any other 4xx, from the server or from a proxy in front of it. */
    class Rejected(
        val status: Int,
        message: String,
    ) : UploadException("$status: $message")

    /** Any other answer: a 5xx, or a malformed success. */
    class ServerError(
        val status: Int,
        message: String,
    ) : UploadException("$status: $message")
}

/**
 * Client of the server's upload API (`/api/v1/uploads*`, server/libs/app/src/controllers/UploadController.cpp), signed
 * in with a device password. Calls block; none of them deletes anything.
 *
 * Network errors are retried through [retries] only where a second send cannot store a file twice: reads, and the
 * parts of a session other than the last. A busy server is waited for here.
 *
 * [http] must not follow redirects, which would take the password elsewhere: build it from [lightcellaHttpClient].
 */
class UploadClient(
    private val baseUrl: HttpUrl,
    private val devicePassword: String,
    private val http: Call.Factory,
    private val retries: RunRetries,
    private val shouldStop: () -> Boolean = { false },
    private val newSessionId: () -> String = { UUID.randomUUID().toString() },
) {
    /**
     * Checks that [baseUrl] is a Lightcella server whose upload API and content hash this client implements, and
     * returns its limits. The first request is not retried: a server that cannot be reached ends the run at once.
     */
    fun connect(): ServerInfo {
        // Public, so a wrong address is told apart from a wrong password.
        execute(Request.Builder().url(url(AUTH_STATUS)).build()).use { response ->
            // A server that is down behind a proxy is not another kind of server.
            if (response.code >= 500) fail(response)
            if (!response.isSuccessful) {
                throw UploadException.UnsupportedServer(
                    "Not a Lightcella server (${response.code})",
                )
            }
            when (response.contract()) {
                Contract.SHARED -> {}

                Contract.APP_BEHIND -> {
                    throw UploadException.AppBehind()
                }

                Contract.SERVER_BEHIND -> {
                    throw UploadException.ServerBehind()
                }

                Contract.NONE -> {
                    throw UploadException.UnsupportedServer("Not a Lightcella server")
                }
            }
        }

        val json =
            retries.retrying {
                execute(authorized("capabilities").build()).use { response ->
                    if (response.code == 404) throw UploadException.UnsupportedServer("Server too old: no capabilities")
                    if (!response.isSuccessful) fail(response)
                    response.jsonObject()
                }
            }
        return json?.let(ServerInfo::parse)
            ?: throw UploadException.UnsupportedServer(
                "Server limits missing, or an upload API this app does not speak",
            )
    }

    /** What the server answers for a hash: [present] it already has the bytes, [blocked] it will refuse them. */
    class Check(
        val present: Set<String>,
        val blocked: Set<String>,
    )

    /**
     * Asks, for each of [contentHashes], whether the account already has the bytes or has chosen not to have them
     * uploaded again. Any other answer, including one this client does not know, means send it.
     */
    fun check(
        contentHashes: Collection<String>,
        info: ServerInfo,
    ): Check {
        val present = mutableSetOf<String>()
        val blocked = mutableSetOf<String>()
        for (batch in contentHashes.chunked(info.checkMaxHashes)) {
            val body = buildJsonObject { put("content_hashes", JsonArray(batch.map(::JsonPrimitive))) }
            val request = authorized("uploads/check").post(body.toString().toRequestBody(JSON)).build()
            val results =
                retries.retrying {
                    execute(request).use { response ->
                        if (!response.isSuccessful) fail(response)
                        response.jsonObject()?.obj("results")
                    }
                } ?: throw UploadException.ServerError(200, "No results in the answer to uploads/check")
            for (hash in batch) {
                when (results.obj(hash)?.string("status")) {
                    "complete" -> present += hash
                    "blocked" -> blocked += hash
                }
            }
        }
        return Check(present, blocked)
    }

    /**
     * Sends [source], unmodified. A file over [ServerInfo.maxSingleRequestSize] goes in parts through an upload session
     * whose id this client chooses (ADR 0037 on the server): [onSession] gets it before the session is opened, and
     * passing it back as [session] in a later run continues where the server says it stopped, or opens the session
     * again under that id when its opening was lost. A session opened for other bytes than [source]'s is not used.
     *
     * Throws [UploadException] for a refusal, [IOException] when the server cannot be reached (the file may then have
     * arrived: check its hash before sending it again), [SourceChangedException] when the file no longer matches, and
     * [CancellationException] when stopped.
     */
    fun upload(
        source: UploadSource,
        info: ServerInfo,
        session: StoredSession? = null,
        onSession: (String) -> Unit = {},
    ): Uploaded {
        if (source.size <= info.maxSingleRequestSize) return uploadWhole(source, info)

        var id = session?.takeIf { it.contentHash == source.contentHash }?.id?.takeIf(STAGING_ID::matches)
        var offset = 0L
        // An id whose opening may still reach the server: opened again under it, a late copy finds that session.
        var reopen: String? = null
        if (id != null) {
            var status = retries.retrying { sessionStatus(id!!) }
            // Every byte arrived: the server says what became of them, unless the session is gone meanwhile.
            if (status?.complete == true) {
                settle(source, id)?.let { return it }
                status = null
            }
            when {
                // Gone: expired, or filed and the record of it dropped. Its hash says which.
                status == null -> {
                    val check = check(listOf(source.contentHash), info)
                    when {
                        source.contentHash in check.present -> return Uploaded(duplicate = false, photoId = null)
                        source.contentHash in check.blocked && !source.allowBlocked -> throw UploadException.Blocked()
                        else -> reopen = id.also { id = null }
                    }
                }

                status.length != source.size -> {
                    id = null
                }

                else -> {
                    offset = status.offset
                }
            }
        }
        // A session that ends under us (expired, cancelled from elsewhere) is replaced once.
        repeat(2) {
            val session =
                id ?: openSession(source, reopen ?: newSessionId(), onSession).let {
                    offset = it.offset
                    it.id
                }
            reopen = null
            val uploaded =
                if (offset == source.size) settle(source, session) else sendParts(source, info, session, offset)
            uploaded?.let { return it }
            id = null
        }
        throw UploadException.ServerError(404, "Upload session lost twice")
    }

    private fun uploadWhole(
        source: UploadSource,
        info: ServerInfo,
    ): Uploaded {
        val body =
            object : RequestBody() {
                override fun contentType() = OCTET_STREAM

                override fun contentLength() = source.size

                // Never sent again by OkHttp itself: a second copy could be stored twice.
                override fun isOneShot() = true

                // Opened per write: a busy answer sends the request again.
                override fun writeTo(sink: BufferedSink) {
                    source.open().use { input ->
                        val bytes = input.source()
                        var remaining = source.size
                        while (remaining > 0) {
                            val read = bytes.read(sink.buffer, minOf(remaining, 64 * 1024L))
                            if (read < 0) throw IOException(SourceChangedException(source))
                            remaining -= read
                            // The last bytes stay in the buffer until the file is known to end with them: once they
                            // are out, the server holds a complete request whatever this side finds next.
                            if (remaining > 0) sink.emitCompleteSegments()
                        }
                        if (input.read() != -1) throw IOException(SourceChangedException(source))
                    }
                }
            }
        val request =
            authorized("uploads") {
                addQueryParameter("original_filename", source.filename)
                addQueryParameter("content_hash", source.contentHash)
                addCompletionFields(source)
            }.header("Upload-Length", source.size.toString()).header("Upload-Complete", "?1").post(body)
        return try {
            execute(request.build()).use { response ->
                if (response.code != 201) fail(response)
                uploaded(response)
            }
        } catch (e: IOException) {
            // OkHttp wraps what the body throws.
            throw (e.cause as? SourceChangedException) ?: e
        }
    }

    /** A session the server opened, or found already open under the same id, and the offset to go on from. */
    private class Opened(
        val id: String,
        val offset: Long,
    )

    /**
     * Opens a session for [source] under [chosen]. Sent again after a network error: a copy under the same id finds the
     * session the first one opened. While another request holds the id the server answers busy, and is asked again for
     * up to [BUSY_BUDGET_SECONDS]. An id the server has for another upload is replaced once.
     */
    private fun openSession(
        source: UploadSource,
        chosen: String,
        onSession: (String) -> Unit,
        replaceInUse: Boolean = true,
    ): Opened {
        // Kept before it is sent: when the answer is lost, the next try asks for the session by this id.
        onSession(chosen)
        val request =
            authorized("uploads") {
                addQueryParameter("original_filename", source.filename)
                addQueryParameter("content_hash", source.contentHash)
                addQueryParameter("staging_id", chosen)
            }.header("Upload-Length", source.size.toString())
                .header("Upload-Complete", "?0")
                .post(ByteArray(0).toRequestBody(OCTET_STREAM))
                .build()
        var waited = 0L
        var wait = 1L
        while (true) {
            // Null while the id is busy.
            val opened =
                try {
                    retries.retrying {
                        execute(request).use { response -> openingAnswer(response, source, chosen, replaceInUse) }
                    }
                } catch (_: IdInUse) {
                    return openSession(source, newSessionId(), onSession, replaceInUse = false)
                }
            if (opened != null) return opened
            if (waited >= BUSY_BUDGET_SECONDS) throw UploadException.InProgress()
            retries.waitSeconds(wait)
            waited += wait
            wait = minOf(wait * 2, MAX_BUSY_BACKOFF_SECONDS)
        }
    }

    /** The server has [chosen] for another upload: a rename, or someone else's. */
    private class IdInUse : Exception()

    /** The session a 201 to the opening request names; null when another request holds [chosen]. */
    private fun openingAnswer(
        response: Response,
        source: UploadSource,
        chosen: String,
        replaceInUse: Boolean,
    ): Opened? {
        val json = response.jsonObject()
        val code = json?.string("code")
        if (response.code == 409 && code == "session_busy") return null
        if (response.code == 422 && code == "staging_id_in_use" && replaceInUse) throw IdInUse()
        if (response.code != 201) throw refusal(response, json)
        // A server that ignores the chosen id cannot be sent the opening again: it would open a second session.
        if (json?.string("staging_id") != chosen) {
            throw UploadException.ServerError(201, "Upload session opened under another id than $chosen")
        }
        // Every byte already arrived through a session opened under this id.
        if (response.header("Upload-Complete") == "?1") return Opened(chosen, source.size)
        val offset = response.header("Upload-Offset")?.toLongOrNull() ?: 0
        if (offset !in 0 until source.size) {
            throw UploadException.ServerError(201, "Upload session at $offset of ${source.size}")
        }
        return Opened(chosen, offset)
    }

    private class SessionStatus(
        val offset: Long,
        val length: Long,
        val complete: Boolean,
    )

    /** Null when the server has no such session: expired, cancelled, or finished and filed. */
    private fun sessionStatus(id: String): SessionStatus? =
        execute(authorized("uploads/$id").head().build()).use { response ->
            if (response.code == 404) return null
            // An answer to HEAD has no body to tell the server's refusal from a proxy's: ask again where there is one.
            if (response.code == 401 || response.code == 403) refusedWithoutBody(response.code)
            if (!response.isSuccessful) fail(response)
            val offset = response.header("Upload-Offset")?.toLongOrNull()
            val length = response.header("Upload-Length")?.toLongOrNull()
            if (offset == null || length == null || offset !in 0..length) {
                throw UploadException.ServerError(response.code, "Upload session status without a valid offset")
            }
            SessionStatus(offset, length, response.header("Upload-Complete") == "?1")
        }

    /** Sends the parts from [startOffset] to the end. Null when the server no longer has the session. */
    private fun sendParts(
        source: UploadSource,
        info: ServerInfo,
        id: String,
        startOffset: Long,
    ): Uploaded? {
        val buffer = ByteArray(info.chunkSize)
        var offset = startOffset
        var input = openAt(source, offset)
        var stalled = 0
        try {
            while (true) {
                if (shouldStop()) throw CancellationException("Upload stopped at $offset of ${source.size}")
                val length = minOf(buffer.size.toLong(), source.size - offset).toInt()
                val last = offset + length == source.size
                var filled = 0
                while (filled < length) {
                    val read = input.read(buffer, filled, length - filled)
                    if (read < 0) break
                    filled += read
                }
                if (filled != length || (last && input.read() != -1)) throw SourceChangedException(source)

                val request =
                    authorized("uploads/$id") { if (last) addCompletionFields(source) }
                        .header("Upload-Offset", offset.toString())
                        .header("Upload-Complete", if (last) "?1" else "?0")
                        .patch(oneShot(buffer, length))
                val serverOffset =
                    try {
                        execute(request.build()).use { response ->
                            when {
                                response.code == 201 -> {
                                    return uploaded(response)
                                }

                                response.code == 404 -> {
                                    // A reason code is a refusal (target_missing); without one the session is gone.
                                    val json = response.jsonObject()
                                    if (json?.string("code") == null) return null
                                    throw refusal(response, json)
                                }

                                // 204: the part is in. 409 with an offset: the server is elsewhere, usually because a
                                // part arrived whose answer did not.
                                response.code == 204 ||
                                    (response.code == 409 && response.header("Upload-Offset") != null) -> {
                                    response.header("Upload-Offset")?.toLongOrNull() ?: fail(response)
                                }

                                response.code == 409 -> {
                                    val json = response.jsonObject()
                                    when (json?.string("code")) {
                                        // Another request is writing it: a copy of this one, sent before.
                                        "session_busy" -> throw UploadException.InProgress()

                                        // Every byte arrived, through a copy of the last part whose answer was lost.
                                        "upload_complete" -> return settle(source, id)
                                    }
                                    throw refusal(response, json)
                                }

                                else -> {
                                    fail(response)
                                }
                            }
                        }
                    } catch (e: IOException) {
                        // The last part may have arrived and been filed.
                        if (last) throw e
                        retries.waitBeforeRetry(e)
                        val status = retries.retrying { sessionStatus(id) } ?: return null
                        if (status.complete) throw UploadException.InProgress()
                        status.offset
                    }
                if (serverOffset !in 0 until source.size) {
                    throw UploadException.ServerError(409, "Upload session at $serverOffset of ${source.size}")
                }
                // Something that keeps answering with the same offset would hold the run here forever.
                stalled = if (serverOffset > offset) 0 else stalled + 1
                if (stalled >
                    MAX_STALLED_PARTS
                ) {
                    throw UploadException.ServerError(409, "Upload session stuck at $serverOffset")
                }
                if (serverOffset != offset + length) {
                    input.close()
                    input = openAt(source, serverOffset)
                }
                offset = serverOffset
            }
        } finally {
            input.close()
        }
    }

    /**
     * What became of session [id], which has every byte: its completing request is sent again with no body, and the
     * server answers as it did the first time (its ADR 0036). Null when the session is gone; [UploadException.InProgress]
     * while the server is still filing it, or cannot tell.
     */
    private fun settle(
        source: UploadSource,
        id: String,
    ): Uploaded? {
        val request =
            authorized("uploads/$id") { addCompletionFields(source) }
                // A session that is not complete after all answers with its offset instead of refusing the empty body.
                .header("Upload-Offset", source.size.toString())
                .header("Upload-Complete", "?1")
                .patch(ByteArray(0).toRequestBody(OCTET_STREAM))
                .build()
        return retries.retrying {
            execute(request).use { response ->
                if (response.code == 201) return@use uploaded(response)
                val json = response.jsonObject()
                when {
                    response.code == 404 && json?.string("code") == null -> null

                    // upload_complete: not filed yet, or what is filed is no longer this upload, until the server drops
                    // the session. session_busy: the first completion is still running. An offset: not complete.
                    response.code == 409 -> throw UploadException.InProgress()

                    else -> throw refusal(response, json)
                }
            }
        }
    }

    /** [source] from [offset] on. A file that ends before it shows as a short read of the next part. */
    private fun openAt(
        source: UploadSource,
        offset: Long,
    ): InputStream {
        val input = source.open()
        try {
            var remaining = offset
            while (remaining > 0) {
                val skipped = input.skip(remaining)
                // skip() may do nothing without being at the end; a read tells which.
                if (skipped > 0) {
                    remaining -= skipped
                } else if (input.read() >= 0) {
                    remaining--
                } else {
                    break
                }
            }
            return input
        } catch (e: Throwable) {
            input.close()
            throw e
        }
    }

    private fun oneShot(
        bytes: ByteArray,
        length: Int,
    ) = object : RequestBody() {
        override fun contentType() = OCTET_STREAM

        override fun contentLength() = length.toLong()

        override fun isOneShot() = true

        override fun writeTo(sink: BufferedSink) {
            sink.write(bytes, 0, length)
        }
    }

    private fun uploaded(response: Response): Uploaded {
        val json =
            response.jsonObject()
                ?: throw UploadException.ServerError(response.code, "Malformed answer to a finished upload")
        return Uploaded(
            duplicate = json.primitive("duplicate")?.booleanOrNull == true,
            photoId =
                json.long("photo_id")?.takeIf {
                    it >
                        0
                },
        )
    }

    /** What the server reads only on the request that completes an upload. */
    private fun HttpUrl.Builder.addCompletionFields(source: UploadSource) {
        if (source.mtimeSeconds > 0) addQueryParameter("client_mtime", source.mtimeSeconds.toString())
        val folder = source.deviceFolder?.takeIf { it.isNotBlank() }
        if (folder != null) addQueryParameter("device_folder", folder)
        // Read on the completing request only; elsewhere the server ignores it.
        if (source.allowBlocked) addQueryParameter("allow_blocked", "true")
    }

    private fun url(
        path: String,
        query: HttpUrl.Builder.() -> Unit = {},
    ): HttpUrl =
        baseUrl
            .newBuilder()
            .addPathSegments("api/v1/$path")
            .apply(query)
            .build()

    private fun authorized(
        path: String,
        query: HttpUrl.Builder.() -> Unit = {},
    ): Request.Builder = Request.Builder().url(url(path, query)).header("Authorization", "Bearer $devicePassword")

    /**
     * Runs [request], sending it again while the server answers busy: 503 with Retry-After when every upload slot is
     * taken, or 429 from a rate limiter in front of it. A 503 without Retry-After (uploads paused) is an answer.
     */
    private fun execute(request: Request): Response {
        var attempt = 0
        while (true) {
            val response =
                try {
                    http.newCall(request).execute()
                } catch (e: IOException) {
                    // A call ended by a stop fails as an IOException too.
                    if (shouldStop()) throw CancellationException("Stopped").apply { initCause(e) }
                    throw e
                }
            val retryAfter = response.retryAfterSeconds()
            if (!(response.code == 503 && retryAfter != null) && response.code != 429) return response
            response.close()
            if (++attempt > BUSY_RETRIES) throw UploadException.Busy()
            retries.waitSeconds((retryAfter ?: 1).coerceIn(1, MAX_BUSY_WAIT_SECONDS))
        }
    }

    /** Retry-After in seconds, or as a date (RFC 9110), as a proxy may send it; null when there is none. */
    private fun Response.retryAfterSeconds(): Long? {
        val value = header("Retry-After") ?: return null
        value.toLongOrNull()?.let { return it }
        return try {
            ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond() -
                System.currentTimeMillis() / 1000
        } catch (_: DateTimeParseException) {
            null
        }
    }

    private fun fail(response: Response): Nothing = throw refusal(response, response.jsonObject())

    /** Throws the refusal an empty hash check gets: it has a body, and needs the same rights as an upload. */
    private fun refusedWithoutBody(status: Int): Nothing {
        val request = authorized("uploads/check").post("""{"content_hashes":[]}""".toRequestBody(JSON)).build()
        execute(request).use { response -> if (!response.isSuccessful) fail(response) }
        throw UploadException.Rejected(status, "Refused by something in front of the server")
    }

    private fun refusal(
        response: Response,
        json: JsonObject?,
    ): UploadException {
        val status = response.code
        val message = json?.string("error") ?: "HTTP $status"
        val code = json?.string("code")
        // Opening a session sends the reason as the error, with no code.
        val destination = listOfNotNull(code, json?.string("error")).firstOrNull { it in DESTINATION_REASONS }
        // A 401 or 403 that is not the server's comes from something in front of it (a proxy's own sign-in, a firewall
        // rule) and says nothing about the account. The server's 401 is JSON and asks for a Bearer token.
        val serversOwn401 = json != null && response.header("WWW-Authenticate")?.startsWith("Bearer") == true
        return when {
            status in 300..399 -> UploadException.UnsupportedServer("Redirected ($status)")
            status == 401 && serversOwn401 -> UploadException.AuthRefused(message)
            status == 409 && code == "blocked" -> UploadException.Blocked()
            status == 422 && code == "hash_mismatch" -> UploadException.HashMismatch(json.string("content_hash"))
            status == 507 -> UploadException.StorageFull(message)
            destination != null -> UploadException.DestinationUnavailable(destination)
            status == 403 && json != null -> UploadException.NotPermitted(message)
            status in 400..499 -> UploadException.Rejected(status, message)
            else -> UploadException.ServerError(status, message)
        }
    }

    private companion object {
        const val BUSY_RETRIES = 5
        const val MAX_BUSY_WAIT_SECONDS = 60L
        const val MAX_STALLED_PARTS = 3

        // How long the opening of a session waits for another request on its id (ADR 0037 decision 5).
        const val BUSY_BUDGET_SECONDS = 120L
        const val MAX_BUSY_BACKOFF_SECONDS = 30L
        val JSON = "application/json".toMediaType()
        val OCTET_STREAM = "application/octet-stream".toMediaType()
        val DESTINATION_REASONS =
            setOf("no_default", "target_missing", "target_ineligible", "target_disabled", "uploads_paused")

        // Session ids are lowercase UUIDs; anything else stored as one must not reach a URL path.
        val STAGING_ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    }
}
