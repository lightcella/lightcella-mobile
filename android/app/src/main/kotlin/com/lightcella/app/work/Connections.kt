package com.lightcella.app.work

import com.lightcella.app.AppState
import com.lightcella.app.LightcellaApp
import com.lightcella.app.data.Connection
import com.lightcella.app.data.Folder
import com.lightcella.app.data.MediaScanner
import com.lightcella.core.FolderRule

/** The connection's life on this phone: taken on, set up once, forgotten. Each call blocks: off the main thread. */
object Connections {
    /**
     * Stores [connection] in place of any other, not set up and with nothing sent; the user's choices stay. False when
     * it could not be written.
     */
    fun adopt(
        app: LightcellaApp,
        connection: Connection,
    ): Boolean {
        // Before it is stored, and though forget() does it too: one cut short left the last connection's state.
        forgetState(app)
        return app.credentials.save(connection)
    }

    private fun forgetState(app: LightcellaApp) {
        app.store.forgetServer()
        app.status.forgetConnection()
    }

    /**
     * After connecting: lists the phone's photos once, so the folders can be shown, and proposes the phone's camera
     * folder unless choices were made before. Nothing is scheduled: that waits for the user ([finishSetup]). Called
     * again after a quit, it keeps the choices made.
     */
    fun offerFolders(app: LightcellaApp) {
        MediaScanner(app).sync(app.store, System.currentTimeMillis() / 1000)
        if (app.status.foldersOffered) return
        if (app.store.rules().isEmpty() && app.store.defaultRule() == FolderRule.Off) {
            for (folder in app.store.folders()) {
                if (isCameraFolder(folder)) app.store.setRule(folder.id, FolderRule.Everything)
            }
        }
        app.status.foldersOffered = true
    }

    /** Whether a choice or setting in [state] differs from what a new install proposes. Picks are not in it. */
    internal fun differsFromDefaults(state: AppState): Boolean {
        val new = AppState()
        return state.defaultRule != new.defaultRule ||
            state.folders.any {
                val proposed = if (isCameraFolder(it)) FolderRule.Everything else FolderRule.Off
                (state.rules[it.id] ?: state.defaultRule) != proposed
            } ||
            state.videos != new.videos ||
            state.useMobileData != new.useMobileData ||
            state.onlyWhileCharging != new.onlyWhileCharging ||
            state.minBattery != new.minBattery ||
            state.waitSeconds != new.waitSeconds
    }

    /** While choosing the folders: forgets every choice and setting, and proposes the folders as on a new install. */
    fun resetChoices(app: LightcellaApp) {
        // First: cut short later, the next listing proposes the camera folder if the choices are gone.
        app.status.foldersOffered = false
        app.store.forgetChoices()
        app.status.resetSettings()
        offerFolders(app)
    }

    /** The phone's own camera folder: not another folder named Camera, nor the one on an SD card. */
    internal fun isCameraFolder(folder: Folder) =
        !folder.removable && folder.path.equals("DCIM/Camera", ignoreCase = true)

    /**
     * The user answered the first screen: with [start], the first backup begins; without, backups stay off, paused
     * when something was chosen so that Resume keeps the choices, and not started when nothing was.
     */
    fun finishSetup(
        app: LightcellaApp,
        start: Boolean,
    ) {
        app.status.setupDone = true
        // One change: nothing queued by arming runs before it is paused.
        QueueThread.run<Unit> {
            Scheduler.arm(app)
            when {
                start -> Scheduler.backupNow(app)

                // Refused if the user left meanwhile; the queue backs up then.
                !nothingChosen(app) -> Scheduler.pause(app)
            }
        }
    }

    private fun nothingChosen(app: LightcellaApp) =
        AppState(
            folders = app.store.folders(),
            rules = app.store.rules(),
            defaultRule = app.store.defaultRule(),
        ).nothingChosen

    /**
     * Forgets the server on this phone, not the user's choices. The password stays valid on the server until it is
     * deleted there.
     */
    fun forget(app: LightcellaApp) {
        // One change, and not set up first: nothing the user changed meanwhile queues a run after it.
        QueueThread.run {
            app.status.setupDone = false
            Scheduler.disarm(app)
        }
        // After any run in progress has stopped writing to the store.
        Backup.exclusive {
            app.credentials.clear()
            forgetState(app)
        }
    }
}
