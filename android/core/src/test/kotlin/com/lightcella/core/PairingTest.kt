package com.lightcella.core

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.QueueDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class PairingTest {
    private val server = MockWebServer()
    private lateinit var client: PairingClient
    private val password = "lcdav_" + "A".repeat(43) + "DwBzhQ"

    @Before
    fun setUp() {
        (server.dispatcher as QueueDispatcher).setFailFast(true)
        server.start()
        client = PairingClient(server.url("/"), lightcellaHttpClient().build())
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

    @Test
    fun cleansCodesAsTyped() {
        assertEquals("K7QF39XM2R", PairingCode.clean("k7qf-39xm-2r"))
        assertEquals("K7QF39XM2R", PairingCode.clean(" K7QF 39XM 2R "))
        assertNull(PairingCode.clean("K7QF39XM2"))
        // 0 and O are both outside the alphabet.
        assertNull(PairingCode.clean("K7QF39XM20"))
        assertEquals("K7QF-39XM-2R", PairingCode.grouped("K7QF39XM2R"))
    }

    @Test
    fun readsOnlyTheWebsQr() {
        val link = ServerAddress.parsePairingLink("https://photos.example:8443/pair#K7QF39XM2R")!!
        assertEquals("https://photos.example:8443/", link.server.toString())
        assertEquals("K7QF39XM2R", link.code)
        assertEquals(
            "https://nas.example/lc/",
            ServerAddress.parsePairingLink("https://nas.example/lc/pair#K7QF39XM2R")!!.server.toString(),
        )
        for (bad in listOf(
            "https://user@photos.example/pair#K7QF39XM2R",
            "https://photos.example/pair?x=1#K7QF39XM2R",
            "https://photos.example/other#K7QF39XM2R",
            "https://photos.example/pair#k7qf39xm2r",
            "https://photos.example/pair",
            "lightcella://pair#K7QF39XM2R",
        )) {
            assertNull(bad, ServerAddress.parsePairingLink(bad))
        }
    }

    @Test
    fun readsAddressesAsTyped() {
        assertEquals("https://nas.local:2283/", ServerAddress.parse("nas.local:2283")!!.toString())
        assertEquals("http://192.168.1.5:8080/", ServerAddress.parse("http://192.168.1.5:8080/")!!.toString())
        assertEquals("http://nas.local/", ServerAddress.parse("nas.local", scheme = "http")!!.toString())
        // An international look-alike shows as what it is.
        assertTrue(ServerAddress.parse("pаypal.com")!!.host.startsWith("xn--"))
        assertNull(ServerAddress.parse("me@nas.local"))
        assertNull(ServerAddress.parse("nas local"))
        assertNull(ServerAddress.parse(""))
    }

    @Test
    fun makesANameTheServerTakes() {
        assertEquals("Pixel 9", ServerAddress.deviceName(" Pixel​ 9‮ "))
        // The server refuses a byte order mark too.
        assertEquals("Pixel 9", ServerAddress.deviceName("\uFEFFPixel 9"))
        val long = ServerAddress.deviceName("é".repeat(40))
        assertTrue(long.toByteArray().size <= 64)
        assertEquals(32, long.length)
    }

    @Test
    fun claimsAndPollsUntilAllowed() {
        respond(200, """{"pairing_id":12,"poll_secret":"s3cret","check":"0472","poll_interval_seconds":5}""")
        val claim = client.claim("K7QF39XM2R", "Pixel 9")
        assertEquals("0472", claim.check)
        val request = server.takeRequest()
        assertEquals("/api/v1/pairing/claim", request.url.encodedPath)
        assertEquals("Bearer K7QF39XM2R", request.headers["Authorization"])
        assertEquals("""{"name":"Pixel 9"}""", request.body!!.utf8())

        respond(200, """{"status":"waiting"}""")
        respond(409, """{"error":"too many","code":"too_many"}""")
        respond(429, """{"error":"slow","code":"slow_down"}""", "Retry-After" to "5")
        respond(200, """{"status":"approved","password":"$password","name":"Pixel 9","expires_at":null}""")
        assertEquals(PollResult.Waiting, client.poll(claim))
        assertEquals(PollResult.TooMany, client.poll(claim))
        val slept = mutableListOf<Long>()
        val approved = client.poll(claim) { slept += it } as PollResult.Approved
        assertEquals(password, approved.password)
        assertNull(approved.expiresAt)
        assertEquals(listOf(5000L), slept)
        val poll = server.takeRequest()
        assertEquals("12", poll.url.queryParameter("id"))
        assertEquals("Bearer s3cret", poll.headers["Authorization"])
    }

    @Test
    fun tellsAWrongCodeFromAServerThatCannotPair() {
        respond(404, """{"error":"Unknown or expired code","code":"unknown_code"}""")
        expect<PairingException.UnknownCode> { client.claim("K7QF39XM2R", "Pixel") }
        respond(404, """{"error":"Not found"}""")
        expect<PairingException.CannotPair> { client.claim("K7QF39XM2R", "Pixel") }
        respond(302, "", "Location" to "https://sso.example/")
        expect<PairingException.CannotPair> { client.claim("K7QF39XM2R", "Pixel") }
        respond(401, "<html>Sign in</html>")
        expect<PairingException.CannotPair> { client.claim("K7QF39XM2R", "Pixel") }
    }

    @Test
    fun anEndedPairingIsOver() {
        respond(404, """{"error":"This pairing is over","code":"pairing_over"}""")
        expect<PairingException.Over> { client.poll(Claim(1, "s", "0000", 5)) }
    }

    @Test
    fun refusesAMalformedPassword() {
        respond(200, """{"status":"approved","password":"lcdav_short","name":"Pixel"}""")
        expect<PairingException.CannotPair> { client.poll(Claim(1, "s", "0000", 5)) }
    }

    private inline fun <reified T : Throwable> expect(block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            if (e is T) return
            throw AssertionError("Expected ${T::class.simpleName}, got $e", e)
        }
        fail("Expected ${T::class.simpleName}")
    }
}
