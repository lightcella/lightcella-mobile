package com.lightcella.app.ui.connect

import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.lightcella.app.MainDispatcherRule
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
}
