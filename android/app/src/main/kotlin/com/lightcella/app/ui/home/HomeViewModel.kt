package com.lightcella.app.ui.home

import androidx.lifecycle.ViewModel
import com.lightcella.app.BackupRepository

/** The home screen: where backups stand, and what to do about it. */
class HomeViewModel(
    private val repository: BackupRepository,
) : ViewModel() {
    val state = repository.state

    fun refresh(scan: Boolean = false) = repository.refresh(scan)

    /** During a run: what sending changes. */
    fun refreshSent() = repository.refreshSent()

    fun backUpNow() = repository.backUpNow()

    fun pause() = repository.pause()

    fun resume() = repository.resume()

    fun backUpWithoutLocation() = repository.backUpWithoutLocation()

    fun autostartSeen() = repository.autostartSeen()

    fun useMobileData() {
        repository.setUseMobileData(true)
        repository.backUpNow()
    }

    /** Forgets the server, for the user to connect again; [onDone] after. */
    fun reconnect(onDone: () -> Unit) = repository.disconnect(onDone)
}
