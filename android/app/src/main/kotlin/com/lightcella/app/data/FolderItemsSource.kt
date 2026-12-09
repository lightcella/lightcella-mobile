package com.lightcella.app.data

import androidx.paging.PagingSource
import androidx.paging.PagingState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * A folder's items, newest first, for its grid: a window at a time, so that the grid holds the ones near the screen
 * and knows how many there are in all. A key is an offset into the folder.
 */
class FolderItemsSource(
    private val store: BackupDatabase,
    private val folderId: Long,
    private val io: CoroutineDispatcher,
) : PagingSource<Int, FolderItem>() {
    override val jumpingSupported get() = true

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, FolderItem> {
        val (start, limit) =
            when (params) {
                is LoadParams.Refresh -> (params.key ?: 0) to params.loadSize

                is LoadParams.Append -> params.key to params.loadSize

                // Up to what is already loaded, and no further than the first item.
                is LoadParams.Prepend -> maxOf(0, params.key - params.loadSize).let { it to params.key - it }
            }
        var offset = start
        var page = withContext(io) { store.folderPage(folderId, offset, limit) }
        // The folder shrank since the window was chosen, and it starts past the end: the last window instead.
        if (params is LoadParams.Refresh && page.items.isEmpty() && offset > 0 && page.total > 0) {
            offset = maxOf(0, page.total - limit)
            page = withContext(io) { store.folderPage(folderId, offset, limit) }
        }
        val end = offset + page.items.size
        return LoadResult.Page(
            data = page.items,
            prevKey = offset.takeIf { it > 0 },
            nextKey = end.takeIf { it < page.total },
            itemsBefore = offset,
            itemsAfter = maxOf(0, page.total - end),
        )
    }

    /** Loads again around the item in view, half a window before it. */
    override fun getRefreshKey(state: PagingState<Int, FolderItem>): Int? =
        state.anchorPosition?.let { maxOf(0, it - state.config.initialLoadSize / 2) }
}
