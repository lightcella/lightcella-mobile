package com.lightcella.app.ui.connect

import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.lightcella.app.MainDispatcherRule
import com.lightcella.app.R
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ConnectFlowTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val server = MockWebServer()

    @After
    fun tearDown() = server.close()

    private fun model() =
        ConnectViewModel(ApplicationProvider.getApplicationContext(), SavedStateHandle(), main.dispatcher)

    private fun ConnectViewModel.enter() =
        enterCode(
            server
                .url("/")
                .toString()
                .removePrefix("http://")
                .removeSuffix("/"),
            "K7QF39XM2R",
            scheme = "http",
        )

    private fun answer(body: String) = server.enqueue(MockResponse.Builder().body(body).build())

    @Test
    fun backDuringAClaimStaysBack() {
        answer("""{"api_contract":{"min":1,"max":1}}""")
        answer("""{"pairing_id":12,"poll_secret":"s","check":"0472","poll_interval_seconds":5}""")
        answer("""{"status":"waiting"}""")
        server.start()
        val model = model()
        model.enter()
        // The claim is under way, its answer not back yet, when the user goes back.
        model.claim()
        model.back()
        main.dispatcher.scheduler.runCurrent()
        assertEquals(Step.START, model.state.value.step)
    }

    private val waiting = """{"pairing_id":12,"poll_secret":"s","check":"0472","poll_interval_seconds":5}"""

    private fun ConnectViewModel.claimNow() {
        claim()
        main.dispatcher.scheduler.runCurrent()
    }

    @Test
    fun aServerThatNeedsANewerAppSaysSoAndStaysOnTheStep() {
        answer("""{"api_contract":{"min":2,"max":3}}""")
        server.start()
        val model = model()
        model.enter()
        model.claimNow()
        assertEquals(Step.CONFIRM, model.state.value.step)
        assertEquals(R.string.connect_app_behind, model.state.value.error)
        // Nothing was claimed on a server the app cannot speak to.
        assertEquals(1, server.requestCount)
    }

    @Test
    fun aClaimSpeaksAnyRangeThatHoldsTheAppsContract() {
        answer("""{"api_contract":{"min":1,"max":4}}""")
        answer(waiting)
        answer("""{"status":"waiting"}""")
        server.start()
        val model = model()
        model.enter()
        model.claimNow()
        assertEquals(Step.WAITING, model.state.value.step)
        assertEquals("0472", model.state.value.check)
    }

    @Test
    fun somethingElseThanALightcellaServerOffersThePassword() {
        for (body in listOf(
            """{"authenticated":false}""",
            "<html>Router login</html>",
            """{"api_contract":{"min":3,"max":1}}""",
        )) {
            answer(body)
        }
        server.start()
        repeat(3) {
            val model = model()
            model.enter()
            model.claimNow()
            assertEquals(Step.PASSWORD, model.state.value.step)
            assertEquals(R.string.connect_cannot_pair, model.state.value.error)
        }
    }

    @Test
    fun aServerThatIsNotThereSaysUnreachable() {
        server.start()
        val model = model()
        model.enter()
        server.close()
        model.claimNow()
        assertEquals(Step.CONFIRM, model.state.value.step)
        assertEquals(R.string.connect_unreachable, model.state.value.error)
    }

    @Test
    fun aPasswordForAServerThatNeedsANewerAppSaysSo() {
        answer("""{"api_contract":{"min":2,"max":2}}""")
        server.start()
        val model = model()
        model.usePassword(
            server
                .url("/")
                .toString()
                .removePrefix("http://")
                .removeSuffix("/"),
            "lcdav_" + "A".repeat(43) + "DwBzhQ",
            scheme = "http",
            httpAccepted = true,
        )
        main.dispatcher.scheduler.runCurrent()
        assertEquals(R.string.connect_app_behind, model.state.value.error)
        assertEquals(false, model.state.value.busy)
    }
}
