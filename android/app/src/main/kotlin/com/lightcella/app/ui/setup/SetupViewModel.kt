package com.lightcella.app.ui.setup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lightcella.app.BackupRepository
import com.lightcella.app.LightcellaApp
import com.lightcella.app.work.Connections
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The first listing of the phone's photos after connecting. It starts as the screen does, once. */
class SetupViewModel(
    private val app: LightcellaApp,
    private val repository: BackupRepository,
    private val io: CoroutineDispatcher,
) : ViewModel() {
    private val _ready = MutableStateFlow(false)

    /** The setup is done: the home screen can show. */
    val ready: StateFlow<Boolean> = _ready

    init {
        viewModelScope.launch {
            // In one go: leaving the screen cancels what follows, and the first backup must start.
            withContext(io) { Connections.setUp(app) }
            repository.refresh()
            _ready.value = true
        }
    }
}
