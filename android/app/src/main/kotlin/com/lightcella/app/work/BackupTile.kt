package com.lightcella.app.work

import android.content.ComponentName
import android.content.Context
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.lightcella.app.LightcellaApp

/** A Quick Settings tile that turns backups on and off, so that needs no trip into the app. */
class BackupTile : TileService() {
    override fun onStartListening() = show()

    // On the main thread: the change is posted, and the tile shows it when the change asks it to (BackupTile.refresh).
    override fun onClick() {
        val app = application as LightcellaApp
        if (!connected(app)) return
        when {
            app.status.paused -> {
                QueueThread.post { Scheduler.resume(this) }
            }

            // Someone holding a locked phone, a thief say, must not stop its photos from leaving it.
            isLocked -> {
                unlockAndRun { QueueThread.post { Scheduler.pause(this) } }
            }

            else -> {
                QueueThread.post { Scheduler.pause(this) }
            }
        }
    }

    private fun show() {
        val tile = qsTile ?: return
        val app = application as LightcellaApp
        tile.state =
            when {
                !connected(app) -> Tile.STATE_UNAVAILABLE
                app.status.paused -> Tile.STATE_INACTIVE
                else -> Tile.STATE_ACTIVE
            }
        tile.updateTile()
    }

    private fun connected(app: LightcellaApp) = app.credentials.exists() && app.status.setupDone

    companion object {
        /** Asks the tile to show the state again, after backups were paused or resumed in the app. */
        fun refresh(context: Context) = requestListeningState(context, ComponentName(context, BackupTile::class.java))
    }
}
