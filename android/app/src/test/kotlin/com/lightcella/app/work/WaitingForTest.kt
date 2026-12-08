package com.lightcella.app.work

import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import androidx.test.core.app.ApplicationProvider
import com.lightcella.app.LightcellaApp
import com.lightcella.app.WaitingFor
import com.lightcella.core.FolderRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities

/** What the home screen says a backup waits for, as the queue stands. */
@RunWith(RobolectricTestRunner::class)
class WaitingForTest {
    private val app = ApplicationProvider.getApplicationContext<LightcellaApp>()

    @Before
    fun setUp() {
        app.status.setupDone = true
        app.status.minBattery = 80
        app.store.setRule(null, FolderRule.Everything)
        RealQueue.start(app)
        val network = app.getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        shadowOf(network).setNetworkCapabilities(network.activeNetwork, caps)
    }

    @After
    fun tearDown() = RealQueue.stop()

    @Suppress("DEPRECATION")
    private fun battery(percent: Int) =
        app.sendStickyBroadcast(
            Intent(Intent.ACTION_BATTERY_CHANGED)
                .putExtra(BatteryManager.EXTRA_LEVEL, percent)
                .putExtra(BatteryManager.EXTRA_SCALE, 100)
                .putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_NOT_CHARGING),
        )

    @Test
    fun underTheMinimumABackupWaitsForIt() {
        battery(50)
        assertEquals(WaitingFor.MINIMUM_BATTERY, Scheduler.waitingFor(app))
    }

    /** A run held under the minimum waits until the battery is well over it: the screen says so, not "soon". */
    @Test
    fun aRunHeldUnderTheMinimumStillWaitsJustOverIt() {
        battery(50)
        Scheduler.backupSoon(app, unscanned = true)
        battery(82)
        assertEquals(WaitingFor.MINIMUM_BATTERY, Scheduler.waitingFor(app))
    }

    @Test
    fun justOverTheMinimumWithNothingHeldNothingWaits() {
        battery(82)
        assertEquals(WaitingFor.NOTHING, Scheduler.waitingFor(app))
    }

    @Test
    fun backUpNowDoesNotWaitForTheMinimum() {
        battery(50)
        app.status.startRequested = true
        assertEquals(WaitingFor.NOTHING, Scheduler.waitingFor(app))
    }
}
