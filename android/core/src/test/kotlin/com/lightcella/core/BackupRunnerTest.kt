package com.lightcella.core

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.QueueDispatcher
import mockwebserver3.SocketEffect
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

class BackupRunnerTest {
    private val server = MockWebServer()
    private val store = MemoryStore()
    private val files = mutableMapOf<Long, ByteArray>()
    private val unmounted = mutableSetOf<String>()
    private var now = 1_000_000L
    private lateinit var runner: BackupRunner

    private val info = ServerInfo("0.4.0", 1000, 1000, 4, 100, setOf(".jpg"))

    @Before
    fun setUp() {
        (server.dispatcher as QueueDispatcher).setFailFast(true)
        server.start()
        val client =
            UploadClient(server.url("/"), "lcdav_x", lightcellaHttpClient().build(), RunRetries(sleep = {}))
        val reader =
            object : MediaReader {
                override fun open(media: ScannedMedia) =
                    files[media.mediaId]?.let(::ByteArrayInputStream) ?: throw IOException("gone")

                override fun mounted(volume: String) = volume !in unmounted
            }
        runner = BackupRunner(store, reader, client, "server-1", clock = { now }, shouldStop = { false })
    }

    @After
    fun tearDown() = server.close()

    private fun add(
        id: Long,
        bytes: String = "photo $id",
        name: String = "IMG_$id.jpg",
        folder: Long = 1,
        mtime: Long = 0,
        volume: String = "external_primary",
    ) {
        files[id] = bytes.toByteArray()
        val media =
            ScannedMedia(
                id,
                volume,
                folder,
                "Camera",
                false,
                name,
                mtime,
                id * 1000,
                id,
                bytes.length.toLong(),
            )
        store.records[id] = BackupRecord(media, firstSeenAt = mtime)
    }

    private fun hashOf(id: Long) = ContentHash.of(ByteArrayInputStream(files[id]))

    private fun respond(
        code: Int,
        body: String = "",
    ) = server.enqueue(
        MockResponse
            .Builder()
            .code(code)
            .body(body)
            .build(),
    )

    private fun checkSays(vararg statuses: Pair<Long, String>) =
        respond(
            200,
            statuses.joinToString(",", """{"results":{""", "}}") { (id, s) -> """"${hashOf(id)}":{"status":"$s"}""" },
        )

    private fun connected() = respond(200, """{"api_contract":{"min":1,"max":1}}""")

    private fun state(id: Long) = store.find(id)!!.state

    @Test
    fun sendsWhatTheServerLacksNewestFirst() {
        add(1)
        add(2)
        add(3)
        checkSays(1L to "complete", 3L to "blocked")
        respond(201, """{"success":true,"duplicate":false,"photo_id":9}""")
        assertTrue(runner.run(info))

        assertEquals(BackupState.UPLOADED, state(1))
        assertEquals(BackupState.UPLOADED, state(2))
        assertEquals(9L, store.find(2)!!.photoId)
        assertEquals(BackupState.BLOCKED, state(3))
        // The check lists the newest first.
        val check = server.takeRequest().body!!.utf8()
        assertTrue(check.indexOf(hashOf(3)) < check.indexOf(hashOf(1)))
        assertEquals("IMG_2.jpg", server.takeRequest().url.queryParameter("original_filename"))
    }

    @Test
    fun aCopyOfAFileSentInTheSameRunIsNotSentAgain() {
        add(1, bytes = "same")
        add(2, bytes = "same", folder = 2)
        checkSays()
        respond(201, """{"success":true,"duplicate":false,"photo_id":9}""")
        assertTrue(runner.run(info))
        assertEquals(BackupState.UPLOADED, state(1))
        assertEquals(BackupState.UPLOADED, state(2))
        assertEquals(9L, store.find(1)!!.photoId)
        // The check, and one upload.
        assertEquals(2, server.requestCount)
    }

    @Test
    fun countsTheFilesItIsDoneWith() {
        val seen = mutableListOf<BackupRunner.Progress>()
        val client =
            UploadClient(server.url("/"), "lcdav_x", lightcellaHttpClient().build(), RunRetries(sleep = {}))
        val reader = MediaReader { files[it.mediaId]?.let(::ByteArrayInputStream) ?: throw IOException("gone") }
        runner =
            BackupRunner(store, reader, client, "server-1", clock = { now }, shouldStop = { false }, onProgress = {
                seen += it
            })
        add(1)
        add(2)
        add(3)
        checkSays(1L to "complete", 3L to "blocked")
        respond(201, """{"success":true,"duplicate":false,"photo_id":9}""")
        assertTrue(runner.run(info))

        assertEquals((0..3).map { BackupRunner.Progress(it, 3) }, seen)
    }

    private fun runnerReadyAt(
        readyAt: Long,
        onProgress: (BackupRunner.Progress) -> Unit = {},
    ) {
        val client =
            UploadClient(server.url("/"), "lcdav_x", lightcellaHttpClient().build(), RunRetries(sleep = {}))
        val reader = MediaReader { files[it.mediaId]?.let(::ByteArrayInputStream) ?: throw IOException("gone") }
        runner =
            BackupRunner(
                store,
                reader,
                client,
                "server-1",
                clock = { now },
                shouldStop = { false },
                readyAt = readyAt,
                onProgress = onProgress,
            )
    }

    @Test
    fun leavesWhatWasModifiedAfterTheReadyTimeWaitingAndUntouched() {
        runnerReadyAt(readyAt = 500)
        add(1, mtime = 500)
        add(2, mtime = 501)
        checkSays()
        respond(201, """{"success":true,"duplicate":false,"photo_id":9}""")
        assertTrue(runner.run(info))
        assertEquals(BackupState.UPLOADED, state(1))
        assertEquals(BackupState.PENDING, state(2))
        assertNull(store.find(2)!!.contentHash)
        assertFalse(
            server
                .takeRequest()
                .body!!
                .utf8()
                .contains(hashOf(2)),
        )
    }

    @Test
    fun aRunWithNothingReadySendsNothing() {
        runnerReadyAt(readyAt = 0)
        add(1, mtime = 1)
        assertTrue(runner.run(info))
        assertEquals(0, server.requestCount)
        assertEquals(BackupState.PENDING, state(1))
    }

    @Test
    fun whatTheUserPickedOrAlreadyStartedDoesNotWait() {
        runnerReadyAt(readyAt = 0)
        add(1, mtime = 9)
        add(2, mtime = 9)
        add(3, mtime = 9)
        store.setPick(listOf(1L), Pick.ALWAYS)
        store.records[2] = store.records[2]!!.copy(sessionId = "s")
        store.records[3] = store.records[3]!!.copy(contentHash = hashOf(3), size = 7)
        assertTrue(store.find(1)!!.isReady(0))
        assertTrue(store.find(2)!!.isReady(0))
        assertTrue(store.find(3)!!.isReady(0))
    }

    @Test
    fun progressCountsOnlyWhatIsReady() {
        val seen = mutableListOf<BackupRunner.Progress>()
        runnerReadyAt(readyAt = 5, onProgress = { seen += it })
        add(1, mtime = 5)
        add(2, mtime = 6)
        checkSays()
        respond(201, """{"success":true,"duplicate":false,"photo_id":9}""")
        assertTrue(runner.run(info))
        assertEquals(listOf(BackupRunner.Progress(0, 1), BackupRunner.Progress(1, 1)), seen)
    }

    @Test
    fun leavesOutWhatTheRulesLeaveOut() {
        add(1, folder = 2)
        store.saveRule(2, FolderRule.Off)
        assertTrue(runner.run(info))
        assertEquals(BackupState.EXCLUDED, state(1))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun aRuleChangedDuringARunIsNotUndone() {
        // The run has read the file as waiting; the folder is turned off while it hashes it.
        add(1, folder = 2)
        val client =
            UploadClient(server.url("/"), "lcdav_x", lightcellaHttpClient().build(), RunRetries(sleep = {}))
        val reader =
            MediaReader {
                store.setRule(2, FolderRule.Off)
                ByteArrayInputStream(files[it.mediaId])
            }
        runner = BackupRunner(store, reader, client, "server-1", clock = { now }, shouldStop = { false })
        assertTrue(runner.run(info))

        assertEquals(BackupState.EXCLUDED, state(1))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun aPhotoSetToNeverDuringARunIsNotSent() {
        add(1)
        val client =
            UploadClient(server.url("/"), "lcdav_x", lightcellaHttpClient().build(), RunRetries(sleep = {}))
        val reader =
            MediaReader {
                store.setPick(listOf(1), Pick.NEVER)
                ByteArrayInputStream(files[it.mediaId])
            }
        runner = BackupRunner(store, reader, client, "server-1", clock = { now }, shouldStop = { false })
        assertTrue(runner.run(info))

        assertEquals(BackupState.EXCLUDED, state(1))
        assertEquals(Pick.NEVER, store.find(1)!!.pick)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun aPickWinsOverTheFolderRule() {
        add(1, folder = 2)
        add(2, folder = 2)
        store.setRule(2, FolderRule.Off)
        store.setPick(listOf(1), Pick.ALWAYS)
        assertEquals(BackupState.PENDING, state(1))
        assertEquals(BackupState.EXCLUDED, state(2))

        store.setRule(2, FolderRule.Everything)
        store.setPick(listOf(2), Pick.NEVER)
        assertEquals(BackupState.PENDING, state(1))
        assertEquals(BackupState.EXCLUDED, state(2))

        // Back to the folder's choice.
        store.setPick(listOf(2), null)
        assertEquals(BackupState.PENDING, state(2))
    }

    @Test
    fun neverLeavesWhatTheServerHasAlone() {
        add(1)
        store.save(store.find(1)!!.copy(state = BackupState.UPLOADED))
        store.setPick(listOf(1), Pick.NEVER)
        assertEquals(BackupState.UPLOADED, state(1))
    }

    @Test
    fun whatWasSentIsAskedAboutAgainWhenTheUserSendsWhatIsMissing() {
        add(1)
        add(2)
        add(3)
        store.save(store.find(1)!!.copy(state = BackupState.UPLOADED, contentHash = hashOf(1), size = 7))
        store.save(store.find(2)!!.copy(state = BackupState.UPLOADED, contentHash = hashOf(2), size = 7))
        store.save(store.find(3)!!.copy(state = BackupState.BLOCKED, contentHash = hashOf(3), size = 7))
        store.requeueSent()
        assertEquals(BackupState.PENDING, state(1))
        assertEquals(BackupState.BLOCKED, state(3))
        assertEquals(hashOf(1), store.find(1)!!.contentHash)

        // The server still refuses the third, has the first and lost the second.
        checkSays(3L to "blocked")
        checkSays(1L to "complete", 2L to "missing")
        respond(201, """{"success":true,"duplicate":false,"photo_id":9}""")
        assertTrue(runner.run(info))

        assertEquals(BackupState.UPLOADED, state(1))
        assertEquals(BackupState.UPLOADED, state(2))
        assertEquals(9L, store.find(2)!!.photoId)
        assertEquals(BackupState.BLOCKED, state(3))
        assertEquals(3, server.requestCount)
    }

    @Test
    fun whatWasSentInAFolderTurnedOffStaysSent() {
        add(1)
        store.save(store.find(1)!!.copy(state = BackupState.UPLOADED, contentHash = hashOf(1), size = 7))
        store.setRule(1, FolderRule.Off)
        store.requeueSent()
        assertEquals(BackupState.UPLOADED, state(1))
    }

    private fun deletedInTheWebApp(id: Long) {
        add(id)
        store.save(store.find(id)!!.copy(state = BackupState.BLOCKED, contentHash = hashOf(id), size = 7))
    }

    @Test
    fun aDeletedPhotoTheUserAgreedToIsSentOnceWithTheOverride() {
        deletedInTheWebApp(1)
        store.setPick(listOf(1), Pick.ANYWAY)
        assertEquals(BackupState.PENDING, state(1))
        checkSays(1L to "blocked")
        respond(201, """{"success":true,"duplicate":false,"photo_id":9}""")
        assertTrue(runner.run(info))

        assertEquals(BackupState.UPLOADED, state(1))
        // Used: deleted in the web app again later, it stays deleted.
        assertEquals(Pick.ALWAYS, store.find(1)!!.pick)
        server.takeRequest()
        assertEquals("true", server.takeRequest().url.queryParameter("allow_blocked"))
    }

    @Test
    fun aDeletedPhotoRefusedDespiteTheAgreementIsNotSentAgain() {
        deletedInTheWebApp(1)
        store.setPick(listOf(1), Pick.ANYWAY)
        checkSays(1L to "blocked")
        respond(409, """{"error":"Blocked","code":"blocked"}""")
        assertTrue(runner.run(info))
        assertEquals(BackupState.BLOCKED, state(1))
        assertEquals(Pick.ALWAYS, store.find(1)!!.pick)

        val asked = server.requestCount
        assertTrue(runner.run(info))
        assertEquals(asked, server.requestCount)
    }

    @Test
    fun anAgreementWithdrawnDuringTheRunIsNotSent() {
        deletedInTheWebApp(1)
        store.setPick(listOf(1), Pick.ANYWAY)
        // Hashed again: the user withdraws while the run reads the file.
        store.save(store.find(1)!!.copy(contentHash = null, size = null))
        val client =
            UploadClient(server.url("/"), "lcdav_x", lightcellaHttpClient().build(), RunRetries(sleep = {}))
        val reader =
            MediaReader {
                store.setPick(listOf(1), null)
                ByteArrayInputStream(files[it.mediaId])
            }
        runner = BackupRunner(store, reader, client, "server-1", clock = { now }, shouldStop = { false })
        checkSays(1L to "blocked")
        assertTrue(runner.run(info))

        assertEquals(1, server.requestCount)
        assertEquals(BackupState.BLOCKED, state(1))
    }

    @Test
    fun theAgreementOutlivesARunThatCouldNotReachTheServer() {
        deletedInTheWebApp(1)
        store.setPick(listOf(1), Pick.ANYWAY)
        checkSays(1L to "blocked")
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())
        runCatching { runner.run(info) }
        assertEquals(Pick.ANYWAY, store.find(1)!!.pick)
        assertEquals(BackupState.PENDING, state(1))
    }

    @Test
    fun theRuleOfNewFoldersLeavesTheFoldersThereAlone() {
        store.saveRule(null, FolderRule.Off)
        add(1, folder = 2)
        store.setRule(null, FolderRule.Everything)

        assertEquals(BackupState.EXCLUDED, state(1))
        assertTrue(store.rules()[2] == FolderRule.Off)
    }

    @Test
    fun aFailedFileInAFolderTurnedOffIsNoLongerReported() {
        add(1, folder = 2)
        store.save(store.find(1)!!.copy(state = BackupState.FAILED, failedAt = now))
        store.setRule(2, FolderRule.Off)
        assertEquals(BackupState.EXCLUDED, state(1))
    }

    @Test
    fun tryAgainRetriesFilesThatFailedRecently() {
        add(1)
        store.save(store.find(1)!!.copy(state = BackupState.FAILED, failedAt = now))
        store.server = "0.4.0 server-1"
        // A run of its own leaves it for the week.
        assertTrue(runner.run(info))
        assertEquals(BackupState.FAILED, state(1))
        assertEquals(0, server.requestCount)

        checkSays(1L to "complete")
        assertTrue(runner.run(info, recheckBlocked = true))
        assertEquals(BackupState.UPLOADED, state(1))
    }

    @Test
    fun failsWhatTheServerCannotTake() {
        add(1, name = "notes.txt")
        add(2, bytes = "")
        add(3, bytes = "x".repeat(1001))
        assertTrue(runner.run(info))
        assertEquals(BackupState.FAILED, state(1))
        assertEquals(BackupState.FAILED, state(2))
        assertEquals("Empty file", store.find(2)!!.error)
        assertEquals(BackupState.FAILED, state(3))
    }

    @Test
    fun filesOnAVolumeThatIsNotMountedAreLeftWaitingNotFailed() {
        add(1, volume = "1a2b-3c4d")
        unmounted += "1a2b-3c4d"
        repeat(BackupRunner.MAX_ATTEMPTS + 1) { assertTrue(runner.run(info)) }
        assertEquals(BackupState.PENDING, state(1))
        assertEquals(0, store.find(1)!!.attempts)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun aFileThatCannotBeReadFailsAfterFiveRuns() {
        add(1)
        files.remove(1L)
        repeat(4) {
            runner.run(info)
            assertEquals(BackupState.PENDING, state(1))
        }
        runner.run(info)
        assertEquals(BackupState.FAILED, state(1))
        // Nothing could be hashed, so nothing was asked.
        assertEquals(0, server.requestCount)
        // Tried again a week later.
        now += 7 * 24 * 3600 + 1
        files[1L] = "photo 1".toByteArray()
        checkSays(1L to "complete")
        runner.run(info)
        assertEquals(BackupState.UPLOADED, state(1))
    }

    @Test
    fun threeRefusalsInARowEndTheRunWithoutCountingAgainstTheFiles() {
        for (id in 1L..4L) add(id)
        checkSays()
        repeat(3) {
            respond(413, "<html>Request too large</html>")
            connected()
            respond(200, CAPABILITIES)
        }
        assertThrowsRejected { runner.run(info) }
        // Three were tried and refused; the fourth was not reached.
        for (id in 1L..4L) assertEquals(0, store.find(id)!!.attempts)
        assertEquals(10, server.requestCount)
    }

    @Test
    fun filesRefusedAgainTheNextRunAreCountedAndTheRestIsSent() {
        for (id in 1L..4L) add(id)
        checkSays()
        repeat(3) {
            respond(413, "<html>Request too large</html>")
            connected()
            respond(200, CAPABILITIES)
        }
        assertThrowsRejected { runner.run(info) }

        checkSays()
        repeat(3) {
            respond(413, "<html>Request too large</html>")
            connected()
            respond(200, CAPABILITIES)
        }
        respond(201, """{"success":true,"duplicate":false,"photo_id":9}""")
        assertTrue(runner.run(info))
        for (id in 2L..4L) assertEquals(1, store.find(id)!!.attempts)
        assertEquals(BackupState.UPLOADED, state(1))
    }

    @Test
    fun aServerErrorKeepsTheSessionForTheNextTry() {
        add(1)
        // Sent in parts.
        val inParts = ServerInfo("0.4.0", 1000, 4, 4, 100, setOf(".jpg"))
        checkSays()
        respond(502, "<html>Bad gateway</html>")
        connected()
        respond(200, CAPABILITIES)
        runner.run(inParts)
        val sessionId = server.takeRequest().let { server.takeRequest().url.queryParameter("staging_id") }
        // The session may have been opened before the error: the next try asks for it by its id.
        assertEquals(sessionId, store.find(1)!!.sessionId)
        assertEquals(BackupState.PENDING, state(1))
    }

    @Test
    fun refusalsBeforeAStopDoNotCountAgainstTheFiles() {
        for (id in 1L..3L) add(id)
        checkSays()
        repeat(2) {
            respond(413, "<html>Request too large</html>")
            connected()
            respond(200, CAPABILITIES)
        }
        // Stopped after two refusals: whether a third would have come is not known.
        val client = UploadClient(server.url("/"), "lcdav_x", lightcellaHttpClient().build(), RunRetries(sleep = {}))
        val reader = MediaReader { ByteArrayInputStream(files[it.mediaId]) }
        val stopping =
            BackupRunner(store, reader, client, "server-1", clock = { now }, shouldStop = { server.requestCount >= 7 })
        assertFalse(stopping.run(info))
        for (id in 1L..3L) assertEquals(0, store.find(id)!!.attempts)
    }

    /** A runner whose reader runs [meanwhile] the second time a file is opened: once hashed, as it is sent. */
    private fun runnerWithScanMeanwhile(meanwhile: () -> Unit): BackupRunner {
        var opened = 0
        val reader =
            MediaReader {
                if (++opened == 2) meanwhile()
                ByteArrayInputStream(files[it.mediaId])
            }
        val client = UploadClient(server.url("/"), "lcdav_x", lightcellaHttpClient().build(), RunRetries(sleep = {}))
        return BackupRunner(store, reader, client, "server-1", clock = { now }, shouldStop = { false })
    }

    @Test
    fun aFileEditedWhileItIsSentIsSentAgain() {
        add(1)
        val scanned = store.find(1)!!.let { it.copy(media = it.media.copy(generation = 99, scannedSize = 20)) }
        checkSays()
        respond(201, """{"success":true,"duplicate":false,"photo_id":9}""")
        assertTrue(runnerWithScanMeanwhile { store.records[1] = scanned }.run(info))
        assertEquals(scanned, store.find(1))
    }

    @Test
    fun aFileGoneWhileItIsSentStaysGone() {
        add(1)
        checkSays()
        respond(201, """{"success":true,"duplicate":false,"photo_id":9}""")
        assertTrue(runnerWithScanMeanwhile { store.records.remove(1L) }.run(info))
        assertNull(store.find(1))
    }

    @Test
    fun aNetworkErrorEndsTheRunAndKeepsTheFilePending() {
        add(1)
        checkSays()
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())
        try {
            runner.run(info)
            throw AssertionError("Expected an IOException")
        } catch (_: IOException) {
        }
        assertEquals(BackupState.PENDING, state(1))
        assertEquals(0, store.find(1)!!.attempts)
    }

    @Test
    fun aBlockedFileIsAskedAboutAgainADayLater() {
        add(1)
        store.save(store.find(1)!!.copy(state = BackupState.BLOCKED, contentHash = hashOf(1), size = 7))
        store.blockedCheckedAt = now
        assertTrue(runner.run(info))
        assertEquals(0, server.requestCount)

        now += 24 * 3600
        checkSays()
        checkSays(1L to "complete")
        assertTrue(runner.run(info))
        assertEquals(BackupState.UPLOADED, state(1))
    }

    @Test
    fun stopsBeforeTheNextFile() {
        add(1)
        val stopping =
            BackupRunner(
                store,
                { ByteArrayInputStream(files[it.mediaId]) },
                UploadClient(server.url("/"), "lcdav_x", lightcellaHttpClient().build(), RunRetries(sleep = {})),
                "server-1",
                clock = { now },
                shouldStop = { true },
            )
        assertFalse(stopping.run(info))
        assertNull(store.find(1)!!.contentHash)
    }

    private fun assertThrowsRejected(block: () -> Unit) {
        try {
            block()
        } catch (_: UploadException.Rejected) {
            return
        }
        throw AssertionError("Expected a refusal")
    }

    private companion object {
        const val CAPABILITIES =
            """{"server_version":"0.4.0",
               "content_hash":{"algorithm":"sha256-leaves","leaf_size":4194304},
               "upload":{"max_file_size":1000,"max_single_request_size":1000,"max_chunk_size":4,
                         "recommended_chunk_size":4,"check_max_hashes":100},
               "extensions":{"image":[".jpg"]}}"""
    }
}
