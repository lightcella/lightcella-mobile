package com.lightcella.app.work

import android.content.ComponentName
import android.content.Context
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.lightcella.app.LightcellaApp

/** A Quick Settings tile that turns backups on and off, so that needs no trip into the app. */
class BackupTile : TileService() {
    override fun onStartListening() = show()

    // On the main thread: the flag is written here, so the tile and a second tap read it at once, and the change of the
    // queue is posted.
    override fun onClick() {
        val app = application as LightcellaApp
        if (!connected(app)) return
        when {
            app.status.paused -> {
                app.status.paused = false
                QueueThread.post { Scheduler.resume(app) }
            }

            // Someone holding a locked phone, a thief say, must not stop its photos from leaving it.
            isLocked -> {
                unlockAndRun {
                    pause(app)
                    show()
                }
            }

            else -> {
                pause(app)
            }
        }
        show()
    }

    private fun pause(app: LightcellaApp) {
        app.status.paused = true
        QueueThread.post { Scheduler.pause(app) }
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
