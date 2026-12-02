package com.lightcella.app.work

import com.lightcella.app.LightcellaApp
import com.lightcella.app.data.Connection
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
        app.status.setupDone = false
        app.status.setProblem(null, System.currentTimeMillis())
        return true
    }

    /**
     * After connecting: lists the phone's photos once, so the folders can be shown, and backs up the camera folders.
     * Other folders, and folders made later, are left out until the user picks them. Then the first backup.
     */
    fun setUp(app: LightcellaApp) {
        if (!app.status.setupDone) {
            MediaScanner(app).sync(app.store, System.currentTimeMillis() / 1000)
            for (folder in app.store.folders()) {
                if (folder.name.equals("Camera", ignoreCase = true)) app.store.setRule(folder.id, FolderRule.Everything)
            }
            app.status.setupDone = true
            Scheduler.arm(app)
        }
        // The user-initiated job is refused if the user left meanwhile; the queue backs up then.
        Scheduler.backupNow(app)
    }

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
