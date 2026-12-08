package com.lightcella.app.work

import android.content.Intent
import android.os.BatteryManager
import com.lightcella.core.Battery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BatteryStateTest {
    private fun broadcast(
        level: Int,
        scale: Int = 100,
        status: Int = BatteryManager.BATTERY_STATUS_DISCHARGING,
        plugged: Int = 0,
    ) = Intent(Intent.ACTION_BATTERY_CHANGED)
        .putExtra(BatteryManager.EXTRA_LEVEL, level)
        .putExtra(BatteryManager.EXTRA_SCALE, scale)
        .putExtra(BatteryManager.EXTRA_STATUS, status)
        .putExtra(BatteryManager.EXTRA_PLUGGED, plugged)

    @Test
    fun aPhonePluggedInButNotChargingIsNotCharging() {
        val weakPort =
            BatteryState.of(
                broadcast(
                    25,
                    status = BatteryManager.BATTERY_STATUS_NOT_CHARGING,
                    plugged = BatteryManager.BATTERY_PLUGGED_USB,
                ),
            )!!
        assertFalse(weakPort.charging)
        assertEquals(Battery.Band.UNDER, weakPort.band(30))
    }

    @Test
    fun chargingAndFullCountAsCharging() {
        assertTrue(BatteryState.of(broadcast(25, status = BatteryManager.BATTERY_STATUS_CHARGING))!!.charging)
        assertTrue(BatteryState.of(broadcast(100, status = BatteryManager.BATTERY_STATUS_FULL))!!.charging)
        assertEquals(
            Battery.Band.OVER,
            BatteryState.of(broadcast(25, status = BatteryManager.BATTERY_STATUS_CHARGING))!!.band(30),
        )
    }

    @Test
    fun theLevelIsRoundedToAPercentOfItsScale() {
        assertEquals(30, BatteryState.of(broadcast(299, scale = 1000))!!.percent)
        assertEquals(29, BatteryState.of(broadcast(294, scale = 1000))!!.percent)
        // At the minimum a run is not held back, so the watcher cannot stop what the start check let go.
        assertTrue(BatteryState.of(broadcast(30))!!.band(30) != Battery.Band.UNDER)
        assertNotNull(BatteryState.of(broadcast(0)))
    }

    @Test
    fun aBroadcastWithoutALevelTellsNothing() {
        assertNull(BatteryState.of(null))
        assertNull(BatteryState.of(Intent(Intent.ACTION_BATTERY_CHANGED)))
        assertNull(BatteryState.of(broadcast(50, scale = 0)))
    }
}
