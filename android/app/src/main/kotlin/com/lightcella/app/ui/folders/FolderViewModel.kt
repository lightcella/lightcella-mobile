package com.lightcella.app.ui.folders

import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lightcella.app.BackupRepository
import com.lightcella.app.data.BackupDatabase
import com.lightcella.core.FolderRule
import com.lightcella.core.Pick
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One folder's screen: its photos, its rule, and the items picked by hand. */
class FolderViewModel(
    private val repository: BackupRepository,
    private val store: BackupDatabase,
    val folderId: Long,
    private val io: CoroutineDispatcher,
) : ViewModel() {
    val state = repository.state

    private val _view = MutableStateFlow<FolderView?>(null)

    /** The grid, read again each time the store is. */
    val view: StateFlow<FolderView?> = _view

    /** The items selected: here, so that it outlives a rotation however large it is. */
    val selection = mutableStateOf(emptySet<Long>())

    init {
        viewModelScope.launch {
            // The latest read only: one still going when the store is read again is dropped.
            repository.state.map { it.readCount }.distinctUntilChanged().collectLatest {
                _view.value =
                    withContext(io) {
                        folderView(
                            folderId,
                            store.folderItems(folderId),
                            store.rules()[folderId] ?: store.defaultRule(),
                        )
                    }
            }
        }
    }

    fun setRule(rule: FolderRule) = repository.setRule(folderId, rule)

    /** Picks the items of [mediaIds] by hand, or lets them follow their folder again with null. */
    fun setPick(
        mediaIds: Set<Long>,
        pick: Pick?,
    ) = repository.setPick(mediaIds, pick)
}
