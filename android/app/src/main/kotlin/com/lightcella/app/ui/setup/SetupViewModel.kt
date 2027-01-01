package com.lightcella.app.ui.setup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lightcella.app.BackupRepository
import com.lightcella.app.LightcellaApp
import com.lightcella.app.work.Connections
import com.lightcella.core.FolderRule
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The first screen after connecting: the phone's photos are listed, then the user chooses the folders and starts the
 * backup or puts it off. Nothing runs before that.
 */
class SetupViewModel(
    private val app: LightcellaApp,
    private val repository: BackupRepository,
    private val io: CoroutineDispatcher,
) : ViewModel() {
    val state = repository.state

    private val _order = MutableStateFlow<List<Long>?>(null)

    /**
     * The folders' ids in the order the list keeps, taken when the choices were first shown: those chosen first, then
     * by size. A folder does not move when its rule changes under the user's finger. Null while the phone is listed.
     */
    val order: StateFlow<List<Long>?> = _order

    private val _busy = MutableStateFlow(false)

    /** An answer or a reset is carried out: a second tap must do nothing. */
    val busy: StateFlow<Boolean> = _busy

    private val picked = MutableStateFlow(false)

    /** Something was chosen or set before, here or for an earlier connection, that a reset would undo. */
    val canReset: Flow<Boolean> =
        combine(state, picked) { state, picked -> picked || Connections.differsFromDefaults(state) }

    init {
        viewModelScope.launch { show { Connections.offerFolders(app) } }
    }

    /** Shows the folders and their choices as [prepare] leaves them. */
    private suspend fun show(prepare: () -> Unit) {
        val ids =
            withContext(io) {
                prepare()
                picked.value = app.store.hasPicks()
                val rules = app.store.rules()
                val default = app.store.defaultRule()
                // folders() lists the largest first, and the sort keeps that among equals.
                app.store
                    .folders()
                    .sortedByDescending { (rules[it.id] ?: default) != FolderRule.Off }
                    .map { it.id }
            }
        repository.refresh().join()
        _order.value = ids
    }

    /** Lists the phone's photos again: a folder Android had not listed yet shows. */
    fun refresh() = repository.refresh(scan = true)

    fun setRule(
        folderId: Long?,
        rule: FolderRule,
    ) = repository.setRule(folderId, rule)

    fun setUseMobileData(on: Boolean) = repository.setUseMobileData(on)

    /** Puts every choice and setting back as on a new install. */
    fun reset() {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            withContext(NonCancellable) { show { Connections.resetChoices(app) } }
            _busy.value = false
        }
    }

    /** Starts the first backup, or with [start] false puts it off; [onDone] once the home screen can show. */
    fun finish(
        start: Boolean,
        onDone: () -> Unit,
    ) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            // In one go: leaving the screen cancels what follows, and the answer must be carried out.
            withContext(NonCancellable + io) { Connections.finishSetup(app, start) }
            repository.refresh().join()
            onDone()
        }
    }
}
