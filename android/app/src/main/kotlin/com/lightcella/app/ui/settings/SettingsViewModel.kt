package com.lightcella.app.ui.settings

import androidx.lifecycle.ViewModel
import com.lightcella.app.BackupRepository

/** When backups may run, and the server this phone is connected to. */
class SettingsViewModel(
    private val repository: BackupRepository,
) : ViewModel() {
    val state = repository.state

    fun setPaused(paused: Boolean) = if (paused) repository.pause() else repository.resume()

    fun setUseMobileData(on: Boolean) = repository.setUseMobileData(on)

    fun setWait(seconds: Long) = repository.setWait(seconds)

    fun setOnlyWhileCharging(on: Boolean) = repository.setOnlyWhileCharging(on)

    fun setMinBattery(percent: Int) = repository.setMinBattery(percent)

    fun setVideos(on: Boolean) = repository.setVideos(on)

    fun backUpWhatIsMissing() = repository.backUpWhatIsMissing()

    /** Forgets the server on this phone; [onDone] after. */
    fun disconnect(onDone: () -> Unit) = repository.disconnect(onDone)
}
