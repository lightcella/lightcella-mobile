package com.lightcella.app.work

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.lightcella.core.Battery
import kotlin.math.roundToInt

/** The battery as Android last reported it: its level in percent, and whether it takes charge now. */
class BatteryState(
    val percent: Int,
    val charging: Boolean,
) {
    /** Where this battery stands against [minimum] (0 for none). */
    fun band(minimum: Int) = Battery.band(percent, charging, minimum)

    companion object {
        /**
         * The state [intent] (an `ACTION_BATTERY_CHANGED`) tells; null when it has no level. The one reading every
         * check of the minimum uses (the start of a run, its watcher, a reading of the level, the home screen), so
         * that they read the same level: charging is the status CHARGING or FULL (a phone on a weak port that does not
         * charge is neither), and the level is rounded. They need not agree on what it means: a run going stops only
         * under the minimum, and a run held under it goes only well over it, or on a charger.
         */
        fun of(intent: Intent?): BatteryState? {
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: return null
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level < 0 || scale <= 0) return null
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
            val charging =
                status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
            return BatteryState((level * 100f / scale).roundToInt(), charging)
        }

        /** The state now: the sticky broadcast is the last one Android sent, read without registering a receiver. */
        fun now(context: Context): BatteryState? =
            of(context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)))
    }
}
