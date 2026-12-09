package com.lightcella.app.ui.folders

import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.lightcella.app.BackupRepository
import com.lightcella.app.data.BackupDatabase
import com.lightcella.app.data.FolderCounts
import com.lightcella.app.data.FolderItemsSource
import com.lightcella.core.FolderRule
import com.lightcella.core.Pick
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/** The question before items deleted in the web app are backed up: what was chosen, and which of it was deleted. */
class DeletedQuestion(
    val selected: Set<Long>,
    val deleted: Set<Long>,
)

/** One folder's screen: its photos a page at a time, its rule, and the items picked by hand. */
class FolderViewModel(
    private val repository: BackupRepository,
    private val store: BackupDatabase,
    val folderId: Long,
    private val io: CoroutineDispatcher,
) : ViewModel() {
    val state = repository.state

    private val readCount = repository.state.map { it.readCount }.distinctUntilChanged()

    /** The read of the store that the source now loading was made after. */
    private var sourceRead = repository.state.value.readCount

    /**
     * The source the pager reads now: set on the pager's thread when it makes one, read on the main thread to
     * invalidate it, so that a change to the store cannot reach only the source before it.
     */
    @Volatile
    private var source: FolderItemsSource? = null

    private val pager =
        Pager(
            PagingConfig(
                pageSize = PAGE,
                prefetchDistance = PAGE,
                initialLoadSize = 2 * PAGE,
                // The pages around the screen: a folder of any size holds as many items as these.
                maxSize = 6 * PAGE,
                jumpThreshold = 3 * PAGE,
            ),
        ) { FolderItemsSource(store, folderId, io).also { source = it } }
            .flow

    private val since =
        repository.state
            .map { ((it.rules[folderId] ?: it.defaultRule) as? FolderRule.Since)?.sinceMillis }
            .distinctUntilChanged()

    /**
     * The grid: the folder's items, with its months and the line of a Since rule. The separators are put in before
     * the cache, so that a rotation shows what was worked out and does not work it out again; a new rule reads the
     * folder again from its start, which is where its rule is chosen.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val entries: Flow<PagingData<GridEntry>> =
        since.flatMapLatest { rule -> pager.map { it.withSeparators(rule) } }.cachedIn(viewModelScope)

    private val _counts = MutableStateFlow<FolderCounts?>(null)

    /** How many items wait, failed or were picked; null while they are counted. */
    val counts: StateFlow<FolderCounts?> = _counts

    /** The items selected: here, so that it outlives a rotation however large it is. */
    val selection = mutableStateOf(emptySet<Long>())

    private val _picked = MutableStateFlow(false)

    /** Whether one of the items selected was picked by hand, which the selection can then undo. */
    val picked: StateFlow<Boolean> = _picked

    private val _asking = MutableStateFlow<DeletedQuestion?>(null)

    /** Set when items to back up include some deleted in the web app: a question for the user. */
    val asking: StateFlow<DeletedQuestion?> = _asking

    init {
        viewModelScope.launch {
            // The latest read only: one still going when the store is read again is dropped.
            readCount.collectLatest { read ->
                // Not for the read the first source was made after: it would load the folder twice on opening.
                if (read != sourceRead) {
                    sourceRead = read
                    source?.invalidate()
                }
                _counts.value = withContext(io) { store.folderCounts(folderId) }
            }
        }
        viewModelScope.launch {
            combine(snapshotFlow { selection.value }, readCount) { chosen, _ -> chosen }.collectLatest { chosen ->
                if (chosen.isEmpty()) {
                    _picked.value = false
                } else {
                    val facts = withContext(io) { store.selectionFacts(folderId, chosen) }
                    _picked.value = facts.picked
                    // Items deleted meanwhile are no longer selected.
                    if (facts.gone.isNotEmpty()) selection.value = chosen - facts.gone
                }
            }
        }
    }

    private var picking: Job? = null

    fun setRule(rule: FolderRule) = repository.setRule(folderId, rule)

    /** The items from [a] to [b] in the order of the grid, both included. */
    suspend fun between(
        a: Long,
        b: Long,
    ): Set<Long> =
        withContext(io) {
            // A drag asks again at each photo it reaches: the one it no longer waits for stops, not just is ignored.
            val signal = CancellationSignal()
            val watch = coroutineContext.job.invokeOnCompletion { if (it != null) signal.cancel() }
            try {
                store.folderIdsBetween(folderId, a, b, signal)
            } catch (e: OperationCanceledException) {
                throw CancellationException("The range is not wanted any more", e)
            } finally {
                watch.dispose()
            }
        }

    /**
     * Picks the items selected by hand, or lets them follow their folder again with null. Always backing up items
     * deleted in the web app is asked first, about those.
     */
    fun pick(pick: Pick?) {
        // What was selected when asked, and one ask at a time: a second tap waits for the first.
        val chosen = selection.value
        if (chosen.isEmpty() || picking?.isActive == true || _asking.value != null) return
        picking =
            viewModelScope.launch {
                val deleted =
                    if (pick ==
                        Pick.ALWAYS
                    ) {
                        withContext(io) { store.selectionFacts(folderId, chosen).blocked }
                    } else {
                        emptyList()
                    }
                if (deleted.isEmpty()) {
                    repository.setPick(chosen, pick)
                    selection.value = emptySet()
                } else {
                    _asking.value = DeletedQuestion(chosen, deleted.toSet())
                }
            }
    }

    /** The answer to [asking]: back up the deleted items anyway, with the rest as chosen, or leave it all as it was. */
    fun answer(backUpAnyway: Boolean) {
        val question = _asking.value ?: return
        _asking.value = null
        if (!backUpAnyway) return
        repository.setPick(question.deleted, Pick.ANYWAY)
        val others = question.selected - question.deleted
        if (others.isNotEmpty()) repository.setPick(others, Pick.ALWAYS)
        selection.value = emptySet()
    }

    private companion object {
        /** About thirty rows of the grid. */
        const val PAGE = 100
    }
}
