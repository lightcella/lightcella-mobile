package com.lightcella.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.QueueDispatcher
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

class UploadClientTest {
    private val server = MockWebServer()
    private val password = "lcdav_" + "A".repeat(43) + "DwBzhQ"
    private val sleeps = mutableListOf<Long>()
    private lateinit var client: UploadClient

    // Small limits so a session fits in a few bytes: files over 10 bytes go in parts of 4.
    private val info =
        ServerInfo(
            serverVersion = "0.4.0",
            maxFileSize = 1000,
            maxSingleRequestSize = 10,
            chunkSize = 4,
            checkMaxHashes = 2,
            extensions = setOf(".jpg"),
        )

    private val sessionId = "0f8fad5b-d9cb-469f-a165-70867728950e"
    private val stored = StoredSession(sessionId, "a".repeat(64))

    // The ids the client chooses for new sessions, in turn; then sessionId.
    private val newIds = ArrayDeque<String>()

    @Before
    fun setUp() {
        // A request with no answer queued fails at once instead of waiting for the read timeout.
        (server.dispatcher as QueueDispatcher).setFailFast(true)
        server.start()
        val retries = RunRetries(sleep = { sleeps += it }, random = kotlin.random.Random(1))
        client =
            UploadClient(server.url("/lc/"), password, lightcellaHttpClient().build(), retries) {
                newIds.removeFirstOrNull() ?: sessionId
            }
    }

    @After
    fun tearDown() = server.close()

    private fun respond(
        code: Int,
        body: String = "",
        vararg headers: Pair<String, String>,
    ) {
        val response = MockResponse.Builder().code(code).body(body)
        for ((name, value) in headers) response.addHeader(name, value)
        server.enqueue(response.build())
    }

    private fun dropAfterRequest() =
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())

    private fun take(): RecordedRequest = server.takeRequest()

    private class Source(
        val bytes: ByteArray,
        override val size: Long = bytes.size.toLong(),
        override val deviceFolder: String? = "Camera",
        override val allowBlocked: Boolean = false,
    ) : UploadSource {
        override val filename = "IMG_1.jpg"
        override val contentHash = "a".repeat(64)
        override val mtimeSeconds = 1700000000L

        override fun open(): InputStream = ByteArrayInputStream(bytes)
    }

    private val capabilities =
        """{"server_version":"0.4.0",
           "content_hash":{"algorithm":"sha256-leaves","leaf_size":4194304},
           "upload":{"max_file_size":10737418240,"max_single_request_size":10485760,"max_chunk_size":16777216,
                     "recommended_chunk_size":4194304,"check_max_hashes":1000,"session_ttl_seconds":604800},
           "extensions":{"image":[".jpg",".HEIC"],"raw":[".dng"],"video":[".mp4"],"sidecar":[".xmp"]}}"""

    @Test
    fun connectReadsTheServerLimits() {
        respond(200, """{"api_contract":{"min":1,"max":1},"needs_setup":false}""")
        respond(200, capabilities)
        val info = client.connect()
        assertEquals(10485760L, info.maxSingleRequestSize)
        assertEquals(4194304, info.chunkSize)
        // The server allows 1000 hashes a request; the app asks fewer at a time.
        assertEquals(100, info.checkMaxHashes)
        assertEquals(setOf(".jpg", ".heic", ".dng", ".mp4"), info.extensions)
        assertTrue(info.accepts("IMG.HEIC"))
        assertFalse(info.accepts("IMG.xmp"))

        assertEquals("/lc/api/v1/auth/status", take().url.encodedPath)
        val request = take()
        assertEquals("/lc/api/v1/capabilities", request.url.encodedPath)
        assertEquals("Bearer $password", request.headers["Authorization"])
    }

    @Test
    fun connectRefusesWhatIsNotALightcellaServer() {
        respond(404, "<html>Not found</html>")
        assertThrows<UploadException.UnsupportedServer> { client.connect() }
        respond(200, """{"status":"ok"}""")
        assertThrows<UploadException.UnsupportedServer> { client.connect() }
        // A redirect is not followed: it would take the password along.
        respond(302, "", "Location" to "https://elsewhere.example/")
        assertThrows<UploadException.UnsupportedServer> { client.connect() }
        assertEquals(3, server.requestCount)
    }

    @Test
    fun connectTellsWhichSideIsBehind() {
        respond(200, """{"api_contract":{"min":2,"max":3}}""")
        assertThrows<UploadException.AppBehind> { client.connect() }
        respond(200, """{"api_contract":{"min":0,"max":0}}""")
        assertThrows<UploadException.UnsupportedServer> { client.connect() }
        // An old server's single number is no range.
        respond(200, """{"api_contract":1}""")
        assertThrows<UploadException.UnsupportedServer> { client.connect() }
        respond(200, """{"api_contract":{"min":3,"max":2}}""")
        assertThrows<UploadException.UnsupportedServer> { client.connect() }
        assertEquals(4, server.requestCount)
    }

    @Test
    fun aRangeBelowTheAppsIsAServerBehind() {
        respond(200, """{"api_contract":{"min":1,"max":2}}""")
        val call =
            okhttp3.OkHttpClient().newCall(
                okhttp3.Request
                    .Builder()
                    .url(server.url("/"))
                    .build(),
            )
        assertEquals(Contract.SERVER_BEHIND, call.execute().use { it.contract(app = 3..4) })
    }

    @Test
    fun connectSpeaksAnyRangeThatHoldsItsContract() {
        respond(200, """{"api_contract":{"min":1,"max":4}}""")
        respond(200, capabilities)
        client.connect()
    }

    @Test
    fun connectRefusesAServerWithAnotherHashOrNoLimits() {
        for (changed in listOf(
            capabilities.replace("\"leaf_size\":4194304", "\"leaf_size\":1048576"),
            capabilities.replace("\"check_max_hashes\":1000", "\"check_max_hashes\":0"),
        )) {
            respond(200, """{"api_contract":{"min":1,"max":1}}""")
            respond(200, changed)
            assertThrows<UploadException.UnsupportedServer> { client.connect() }
        }
    }

    @Test
    fun connectDoesNotRetryTheFirstRequest() {
        dropAfterRequest()
        assertThrows<IOException> { client.connect() }
        assertEquals(1, server.requestCount)
        assertTrue(sleeps.isEmpty())
    }

    @Test
    fun checkAsksInBatchesAndReadsEachStatus() {
        val a = "a".repeat(64)
        val b = "b".repeat(64)
        val c = "c".repeat(64)
        respond(200, """{"results":{"$a":{"status":"complete"},"$b":{"status":"blocked"}}}""")
        respond(200, """{"results":{"$c":{"status":"something_new"}}}""")
        val check = client.check(listOf(a, b, c), info)
        assertEquals(setOf(a), check.present)
        assertEquals(setOf(b), check.blocked)
        val first = Json.parseToJsonElement(take().body!!.utf8()).jsonObject
        assertEquals("""["$a","$b"]""", first["content_hashes"].toString())
    }

    @Test
    fun checkRetriesANetworkError() {
        dropAfterRequest()
        respond(200, """{"results":{}}""")
        client.check(listOf("a".repeat(64)), info)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun aRunGivesUpAfterThreeNetworkRetries() {
        repeat(4) { dropAfterRequest() }
        assertThrows<IOException> { client.check(listOf("a".repeat(64)), info) }
        assertEquals(4, server.requestCount)
    }

    @Test
    fun sendsASmallFileWhole() {
        respond(201, """{"success":true,"duplicate":false,"staging_id":"$sessionId","photo_id":42}""")
        val uploaded = client.upload(Source("0123456789".toByteArray()), info)
        assertFalse(uploaded.duplicate)
        assertEquals(42L, uploaded.photoId)

        val request = take()
        assertEquals("POST", request.method)
        assertEquals("/lc/api/v1/uploads", request.url.encodedPath)
        assertEquals("IMG_1.jpg", request.url.queryParameter("original_filename"))
        assertEquals("a".repeat(64), request.url.queryParameter("content_hash"))
        assertEquals("1700000000", request.url.queryParameter("client_mtime"))
        assertEquals("Camera", request.url.queryParameter("device_folder"))
        assertNull(request.url.queryParameter("allow_blocked"))
        assertEquals("10", request.headers["Upload-Length"])
        assertEquals("?1", request.headers["Upload-Complete"])
        assertEquals("0123456789", request.body!!.utf8())
    }

    @Test
    fun doesNotResendAWholeFileAfterANetworkError() {
        dropAfterRequest()
        assertThrows<IOException> { client.upload(Source("abc".toByteArray()), info) }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun waitsForABusyServer() {
        respond(503, """{"error":"Server busy"}""", "Retry-After" to "1")
        respond(201, """{"success":true,"duplicate":false}""")
        client.upload(Source("abc".toByteArray()), info)
        assertEquals(2, server.requestCount)
        assertEquals(listOf(1000L), sleeps)
        // The body was sent again in full.
        take()
        assertEquals("abc", take().body!!.utf8())
    }

    @Test
    fun waitsForABusyServerThatGivesADate() {
        val inTenSeconds =
            java.time.ZonedDateTime
                .now(java.time.ZoneOffset.UTC)
                .plusSeconds(10)
                .format(java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
        respond(503, "", "Retry-After" to inTenSeconds)
        respond(201, """{"success":true,"duplicate":false}""")
        client.upload(Source("abc".toByteArray()), info)
        assertEquals(2, server.requestCount)
        assertTrue(sleeps.size in 8..10)
    }

    @Test
    fun givesUpOnAServerThatStaysBusy() {
        repeat(6) { respond(503, "", "Retry-After" to "1") }
        assertThrows<UploadException.Busy> { client.upload(Source("abc".toByteArray()), info) }
        assertEquals(6, server.requestCount)
    }

    @Test
    fun readsPausedUploadsAsAnAnswerNotAsBusy() {
        respond(503, """{"error":"Upload destination unavailable","code":"uploads_paused"}""")
        val e =
            assertThrows<UploadException.DestinationUnavailable> { client.upload(Source("abc".toByteArray()), info) }
        assertEquals("uploads_paused", e.reason)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun tellsTheServersRefusalsApart() {
        respond(401, """{"error":"Invalid or expired device password"}""", "WWW-Authenticate" to "Bearer")
        assertThrows<UploadException.AuthRefused> { client.upload(Source("abc".toByteArray()), info) }
        // A proxy's own sign-in says nothing about the password, even in JSON.
        respond(401, "<html>Sign in</html>", "WWW-Authenticate" to "Bearer")
        assertThrows<UploadException.Rejected> { client.upload(Source("abc".toByteArray()), info) }
        respond(401, """{"error":"Sign in"}""", "WWW-Authenticate" to "Basic realm=\"proxy\"")
        assertThrows<UploadException.Rejected> { client.upload(Source("abc".toByteArray()), info) }
        respond(403, """{"error":"Insufficient permissions"}""")
        assertThrows<UploadException.NotPermitted> { client.upload(Source("abc".toByteArray()), info) }
        respond(409, """{"error":"You deleted this photo","code":"blocked"}""")
        assertThrows<UploadException.Blocked> { client.upload(Source("abc".toByteArray()), info) }
        respond(507, """{"error":"Insufficient disk space"}""")
        assertThrows<UploadException.StorageFull> { client.upload(Source("abc".toByteArray()), info) }
        respond(422, """{"error":"Content hash mismatch","code":"hash_mismatch","content_hash":"${"b".repeat(64)}"}""")
        val mismatch = assertThrows<UploadException.HashMismatch> { client.upload(Source("abc".toByteArray()), info) }
        assertEquals("b".repeat(64), mismatch.serverHash)
    }

    @Test
    fun ignoresAnAnswerTooLargeToBeTheServers() {
        respond(401, """{"error":"${"x".repeat(70 * 1024)}"}""")
        assertThrows<UploadException.Rejected> { client.upload(Source("abc".toByteArray()), info) }
    }

    @Test
    fun noticesAFileThatChangedAfterHashing() {
        assertThrows<SourceChangedException> { client.upload(Source("abc".toByteArray(), size = 4), info) }
        assertThrows<SourceChangedException> { client.upload(Source("abcd".toByteArray(), size = 3), info) }
    }

    @Test
    fun neverLetsTheServerHaveAWholeFileThatGrew() {
        // Two full 8 KiB buffer segments: written eagerly, the server would hold a complete request before the extra
        // byte is noticed.
        val grown = Source(ByteArray(16385), size = 16384)
        respond(201, """{"success":true,"duplicate":false}""")
        assertThrows<SourceChangedException> {
            client.upload(grown, ServerInfo("0.4.0", 1 shl 20, 1 shl 20, 4, 2, setOf(".jpg")))
        }
        val arrived = server.takeRequest(1, java.util.concurrent.TimeUnit.SECONDS)
        assertTrue(arrived == null || arrived.bodySize < 16384)
    }

    private val large = "0123456789ABCD".toByteArray()

    private fun sessionCreated() =
        respond(
            201,
            """{"staging_id":"$sessionId"}""",
            "Upload-Offset" to "0",
            "Upload-Complete" to "?0",
        )

    private fun partIn(offset: Int) = respond(204, "", "Upload-Offset" to "$offset", "Upload-Complete" to "?0")

    @Test
    fun sendsALargeFileInParts() {
        sessionCreated()
        partIn(4)
        partIn(8)
        partIn(12)
        respond(201, """{"success":true,"duplicate":false,"photo_id":7}""")
        val sessions = mutableListOf<String>()
        val uploaded = client.upload(Source(large), info, onSession = { sessions += it })
        assertEquals(7L, uploaded.photoId)
        assertEquals(listOf(sessionId), sessions)

        val create = take()
        assertEquals(sessionId, create.url.queryParameter("staging_id"))
        assertEquals("14", create.headers["Upload-Length"])
        assertEquals("?0", create.headers["Upload-Complete"])
        assertNull(create.url.queryParameter("client_mtime"))
        val parts = List(4) { take() }
        assertEquals(listOf("0", "4", "8", "12"), parts.map { it.headers["Upload-Offset"] })
        assertEquals(listOf("0123", "4567", "89AB", "CD"), parts.map { it.body!!.utf8() })
        assertEquals(listOf("?0", "?0", "?0", "?1"), parts.map { it.headers["Upload-Complete"] })
        assertTrue(parts.all { it.method == "PATCH" && it.url.encodedPath == "/lc/api/v1/uploads/$sessionId" })
        // The date and the folder go with the request that completes the upload.
        assertEquals("1700000000", parts.last().url.queryParameter("client_mtime"))
        assertEquals("Camera", parts.last().url.queryParameter("device_folder"))
        assertNull(parts.first().url.queryParameter("client_mtime"))
    }

    @Test
    fun goesOnFromWhereTheServerSaysItIs() {
        sessionCreated()
        respond(409, """{"error":"Offset mismatch"}""", "Upload-Offset" to "8")
        partIn(12)
        respond(201, """{"success":true,"duplicate":false}""")
        client.upload(Source(large), info)
        take()
        assertEquals(listOf("0", "8", "12"), List(3) { take().headers["Upload-Offset"] })
    }

    @Test
    fun resumesAfterAPartIsLost() {
        sessionCreated()
        partIn(4)
        dropAfterRequest()
        respond(200, "", "Upload-Offset" to "8", "Upload-Length" to "14", "Upload-Complete" to "?0")
        partIn(12)
        respond(201, """{"success":true,"duplicate":false}""")
        client.upload(Source(large), info)
        val requests = List(6) { take() }
        assertEquals(listOf("POST", "PATCH", "PATCH", "HEAD", "PATCH", "PATCH"), requests.map { it.method })
        assertEquals("89AB", requests[4].body!!.utf8())
    }

    @Test
    fun doesNotResendTheLastPartAfterANetworkError() {
        sessionCreated()
        partIn(4)
        partIn(8)
        partIn(12)
        dropAfterRequest()
        assertThrows<IOException> { client.upload(Source(large), info) }
        assertEquals(5, server.requestCount)
    }

    @Test
    fun continuesAStoredSession() {
        respond(200, "", "Upload-Offset" to "12", "Upload-Length" to "14", "Upload-Complete" to "?0")
        respond(201, """{"success":true,"duplicate":false}""")
        client.upload(Source(large), info, session = stored)
        assertEquals("HEAD", take().method)
        val last = take()
        assertEquals("12", last.headers["Upload-Offset"])
        assertEquals("CD", last.body!!.utf8())
    }

    @Test
    fun aStoredSessionThatIsGoneWithTheFileFiledIsDone() {
        respond(404)
        respond(200, """{"results":{"${"a".repeat(64)}":{"status":"complete"}}}""")
        // This app most likely sent it: the answer to its last part was lost.
        assertFalse(client.upload(Source(large), info, session = stored).duplicate)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun aStoredSessionThatIsGoneIsOpenedAgainUnderItsId() {
        newIds += otherId
        respond(404)
        respond(200, """{"results":{}}""")
        sessionCreated()
        partIn(4)
        partIn(8)
        partIn(12)
        respond(201, """{"success":true,"duplicate":false}""")
        client.upload(Source(large), info, session = stored)
        assertEquals(7, server.requestCount)
        take()
        take()
        // Its opening may have been lost on the way and still arrive: under the same id, that copy finds this session.
        assertEquals(sessionId, take().url.queryParameter("staging_id"))
    }

    private fun sessionHasEveryByte() =
        respond(200, "", "Upload-Offset" to "14", "Upload-Length" to "14", "Upload-Complete" to "?1")

    private val uploadComplete = """{"error":"Upload already complete","code":"upload_complete"}"""

    @Test
    fun aSessionWithEveryByteIsAskedForItsPhoto() {
        sessionHasEveryByte()
        respond(201, """{"success":true,"duplicate":false,"photo_id":9}""")
        assertEquals(9L, client.upload(Source(large), info, session = stored).photoId)
        assertEquals("HEAD", take().method)
        // The completing request again, with no body: the server answers as it did the first time.
        val again = take()
        assertEquals("PATCH", again.method)
        assertEquals("/lc/api/v1/uploads/$sessionId", again.url.encodedPath)
        assertEquals(0L, again.bodySize)
        assertEquals("?1", again.headers["Upload-Complete"])
        assertEquals("14", again.headers["Upload-Offset"])
    }

    @Test
    fun aCompleteSessionGoneMeanwhileIsAskedAboutByItsHash() {
        sessionHasEveryByte()
        respond(404)
        respond(200, """{"results":{"${"a".repeat(64)}":{"status":"complete"}}}""")
        assertFalse(client.upload(Source(large), info, session = stored).duplicate)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun aGoneSessionOfABlockedFileIsNotSentAgain() {
        respond(404)
        respond(200, """{"results":{"${"a".repeat(64)}":{"status":"blocked"}}}""")
        assertThrows<UploadException.Blocked> { client.upload(Source(large), info, session = stored) }
        assertEquals(2, server.requestCount)
    }

    @Test
    fun aFileTheUserAgreedToSendAnywayGoesWithTheOverride() {
        respond(201, """{"success":true,"duplicate":false,"photo_id":42}""")
        client.upload(Source("0123456789".toByteArray(), allowBlocked = true), info)
        assertEquals("true", take().url.queryParameter("allow_blocked"))
    }

    @Test
    fun theOverrideGoesWithTheLastPartOnly() {
        sessionCreated()
        partIn(4)
        partIn(8)
        partIn(12)
        respond(201, """{"success":true,"duplicate":false,"photo_id":7}""")
        client.upload(Source(large, allowBlocked = true), info)
        val requests = List(5) { take() }
        assertEquals(listOf(null, null, null, null, "true"), requests.map { it.url.queryParameter("allow_blocked") })
    }

    @Test
    fun aGoneSessionOfABlockedFileTheUserAgreedToIsStartedAgain() {
        respond(404)
        respond(200, """{"results":{"${"a".repeat(64)}":{"status":"blocked"}}}""")
        sessionCreated()
        partIn(4)
        partIn(8)
        partIn(12)
        respond(201, """{"success":true,"duplicate":false,"photo_id":7}""")
        assertEquals(7L, client.upload(Source(large, allowBlocked = true), info, session = stored).photoId)
    }

    @Test
    fun aSessionForOtherBytesIsNotUsed() {
        sessionCreated()
        partIn(4)
        partIn(8)
        partIn(12)
        respond(201, """{"success":true,"duplicate":false}""")
        client.upload(Source(large), info, session = StoredSession(sessionId, "b".repeat(64)))
        assertEquals("POST", take().method)
    }

    @Test
    fun readsTheServersRefusalOfAHeadWhereItHasABody() {
        respond(401)
        respond(401, """{"error":"Invalid or expired device password"}""", "WWW-Authenticate" to "Bearer")
        assertThrows<UploadException.AuthRefused> { client.upload(Source(large), info, session = stored) }
        assertEquals("HEAD", take().method)
        assertEquals("/lc/api/v1/uploads/check", take().url.encodedPath)
    }

    @Test
    fun readsADestinationRefusalOnTheLastPart() {
        sessionCreated()
        partIn(4)
        partIn(8)
        partIn(12)
        respond(404, """{"error":"Upload destination unavailable","code":"target_missing"}""")
        val e = assertThrows<UploadException.DestinationUnavailable> { client.upload(Source(large), info) }
        assertEquals("target_missing", e.reason)
    }

    @Test
    fun givesUpOnASessionThatDoesNotMove() {
        sessionCreated()
        repeat(4) { respond(409, """{"error":"Offset mismatch"}""", "Upload-Offset" to "0") }
        assertThrows<UploadException.ServerError> { client.upload(Source(large), info) }
    }

    @Test
    fun aStopDuringAWholeUploadIsAStop() {
        var stopped = false
        val calls = StoppableCalls(lightcellaHttpClient().build()) { stopped }
        val stoppable =
            UploadClient(server.url("/lc/"), password, calls, RunRetries(sleep = {}), shouldStop = { stopped })
        server.enqueue(
            MockResponse
                .Builder()
                .code(201)
                .body("{}")
                .onResponseStart(SocketEffect.Stall)
                .build(),
        )
        val worker =
            Thread {
                Thread.sleep(200)
                stopped = true
                calls.cancel()
            }
        worker.start()
        assertThrows<java.util.concurrent.CancellationException> { stoppable.upload(Source("abc".toByteArray()), info) }
        worker.join()
    }

    @Test
    fun aSessionStillBeingWrittenIsLeftForTheNextRun() {
        sessionHasEveryByte()
        respond(409, uploadComplete)
        assertThrows<UploadException.InProgress> { client.upload(Source(large), info, session = stored) }

        // The first completion is still running.
        sessionHasEveryByte()
        busy()
        assertThrows<UploadException.InProgress> { client.upload(Source(large), info, session = stored) }

        sessionCreated()
        busy()
        assertThrows<UploadException.InProgress> { client.upload(Source(large), info) }
    }

    @Test
    fun refusesAStagingIdThatIsNotTheServers() {
        respond(201, """{"staging_id":"../../admin"}""")
        assertThrows<UploadException.ServerError> { client.upload(Source(large), info) }
        // A stored id of the wrong shape is not sent either: a new session is opened.
        sessionCreated()
        partIn(4)
        partIn(8)
        partIn(12)
        respond(201, """{"success":true,"duplicate":false}""")
        client.upload(Source(large), info, session = StoredSession("../x", "a".repeat(64)))
        take()
        assertEquals("POST", take().method)
    }

    private val otherId = "7c9e6679-7425-40de-944b-e07fc1f90ae7"

    private fun partsToTheEnd() {
        partIn(4)
        partIn(8)
        partIn(12)
        respond(201, """{"success":true,"duplicate":false,"photo_id":7}""")
    }

    @Test
    fun anOpeningWhoseAnswerIsLostIsSentAgainUnderTheSameId() {
        dropAfterRequest()
        sessionCreated()
        partsToTheEnd()
        val sessions = mutableListOf<String>()
        assertEquals(7L, client.upload(Source(large), info, onSession = { sessions += it }).photoId)
        val (first, again) = List(2) { take() }
        assertEquals(listOf("POST", "POST"), listOf(first.method, again.method))
        assertEquals(sessionId, first.url.queryParameter("staging_id"))
        assertEquals(sessionId, again.url.queryParameter("staging_id"))
        // Known before the first copy was sent.
        assertEquals(listOf(sessionId), sessions)
    }

    @Test
    fun anOpeningSentAgainGoesOnFromWhereTheSessionIs() {
        dropAfterRequest()
        respond(201, """{"staging_id":"$sessionId"}""", "Upload-Offset" to "8", "Upload-Complete" to "?0")
        partIn(12)
        respond(201, """{"success":true,"duplicate":false}""")
        client.upload(Source(large), info)
        take()
        take()
        assertEquals(listOf("8", "12"), List(2) { take().headers["Upload-Offset"] })
    }

    @Test
    fun anOpeningSentAgainToACompleteSessionAsksForItsPhoto() {
        respond(201, """{"staging_id":"$sessionId"}""", "Upload-Offset" to "14", "Upload-Complete" to "?1")
        respond(201, """{"success":true,"duplicate":false,"photo_id":9}""")
        assertEquals(9L, client.upload(Source(large), info).photoId)
        take()
        assertEquals(0L, take().bodySize)
    }

    @Test
    fun aLastPartSentAgainToACompleteSessionAsksForItsPhoto() {
        sessionCreated()
        partIn(4)
        partIn(8)
        partIn(12)
        // The answer to the first copy was lost; this copy finds the session complete.
        respond(409, uploadComplete)
        respond(201, """{"success":true,"duplicate":false,"photo_id":9}""")
        assertEquals(9L, client.upload(Source(large), info).photoId)
        assertEquals(6, server.requestCount)
    }

    private fun busy() = respond(409, """{"error":"Another request is writing this upload","code":"session_busy"}""")

    @Test
    fun anOpeningWaitsWhileAnotherRequestHoldsItsId() {
        busy()
        busy()
        sessionCreated()
        partsToTheEnd()
        client.upload(Source(large), info)
        assertEquals(listOf(1000L, 1000L, 1000L), sleeps)
        assertEquals(List(3) { sessionId }, List(3) { take().url.queryParameter("staging_id") })
    }

    @Test
    fun anOpeningBusyForTwoMinutesIsLeftForTheNextRun() {
        // Waits of 1, 2, 4, 8, 16, 30, 30 and 30 seconds.
        repeat(9) { busy() }
        val sessions = mutableListOf<String>()
        assertThrows<UploadException.InProgress> {
            client.upload(Source(large), info, onSession = { sessions += it })
        }
        assertEquals(121, sleeps.size)
        assertEquals(9, server.requestCount)
        assertEquals(listOf(sessionId), sessions)
    }

    @Test
    fun anIdInUseForAnotherUploadIsReplacedOnce() {
        newIds += otherId
        val inUse = """{"error":"This staging_id is in use","code":"staging_id_in_use"}"""
        respond(422, inUse)
        sessionCreated()
        partsToTheEnd()
        val sessions = mutableListOf<String>()
        client.upload(Source(large), info, onSession = { sessions += it })
        assertEquals(listOf(otherId, sessionId), sessions)
        assertEquals(listOf(otherId, sessionId), List(2) { take().url.queryParameter("staging_id") })

        newIds += otherId
        respond(422, inUse)
        respond(422, inUse)
        assertThrows<UploadException.Rejected> { client.upload(Source(large), info) }
    }

    @Test
    fun aServerThatIgnoresTheChosenIdIsNotUsed() {
        newIds += otherId
        sessionCreated()
        assertThrows<UploadException.ServerError> { client.upload(Source(large), info) }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun noticesALargeFileThatChanged() {
        sessionCreated()
        partIn(4)
        partIn(8)
        assertThrows<SourceChangedException> { client.upload(Source(large.copyOf(11), size = 14), info) }
    }

    private inline fun <reified T : Throwable> assertThrows(block: () -> Unit): T {
        try {
            block()
        } catch (e: Throwable) {
            if (e is T) return e
            throw AssertionError("Expected ${T::class.simpleName}, got $e", e)
        }
        fail("Expected ${T::class.simpleName}")
        throw IllegalStateException()
    }
}
