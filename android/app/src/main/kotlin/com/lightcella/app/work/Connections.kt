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
     * Stores [connection] in place of any other, and starts over from it: no records, not set up. False when it could
     * not be written.
     */
    fun adopt(
        app: LightcellaApp,
        connection: Connection,
    ): Boolean {
        if (!app.credentials.save(connection)) return false
        app.store.reset()
        app.status.foldersOffered = false
        app.status.setupDone = false
        app.status.setProblem(null, System.currentTimeMillis())
        return true
    }

    /**
     * After connecting: lists the phone's photos once, so the folders can be shown, and proposes the phone's camera
     * folder. Nothing is scheduled: that waits for the user ([finishSetup]). Called again after a quit, it keeps the
     * choices made.
     */
    fun offerFolders(app: LightcellaApp) {
        MediaScanner(app).sync(app.store, System.currentTimeMillis() / 1000)
        if (app.status.foldersOffered) return
        for (folder in app.store.folders()) {
            if (isCameraFolder(folder)) app.store.setRule(folder.id, FolderRule.Everything)
        }
        app.status.foldersOffered = true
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

    /** Forgets the server on this phone. The password stays valid on the server until it is deleted there. */
    fun forget(app: LightcellaApp) {
        Scheduler.disarm(app)
        // After any run in progress has stopped writing to the store.
        Backup.exclusive {
            app.credentials.clear()
            app.store.reset()
            app.status.clear()
        }
    }
}
