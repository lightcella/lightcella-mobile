package com.lightcella.app.ui.notbackedup

import androidx.lifecycle.ViewModel
import com.lightcella.app.BackupRepository

/** The files that were not backed up, and why. */
class NotBackedUpViewModel(
    private val repository: BackupRepository,
) : ViewModel() {
    val state = repository.state

    fun tryAgain() = repository.backUpNow()
}
