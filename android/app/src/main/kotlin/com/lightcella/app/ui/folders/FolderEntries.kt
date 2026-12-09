package com.lightcella.app.ui.folders

import androidx.paging.PagingData
import androidx.paging.insertSeparators
import androidx.paging.map
import com.lightcella.app.data.FolderItem
import com.lightcella.app.ui.common.Words
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

/**
 * A folder's items as the grid shows them: each month's first item preceded by the month, and, with a Since rule
 * ([sinceMillis]), the line of the rule before the first item it leaves out.
 */
fun PagingData<FolderItem>.withSeparators(sinceMillis: Long?): PagingData<GridEntry> =
    map<FolderItem, GridEntry> { GridEntry.Item(it) }
        .insertSeparators { before, after ->
            limitBetween((before as? GridEntry.Item)?.item, (after as? GridEntry.Item)?.item, sinceMillis)
        }.insertSeparators { before, after -> monthBetween(before, after, sinceMillis) }

/** The line of a Since rule goes between the last item it takes in and the first it leaves out. */
internal fun limitBetween(
    before: FolderItem?,
    after: FolderItem?,
    sinceMillis: Long?,
): GridEntry? =
    if (sinceMillis != null && after != null && after.takenMillis < sinceMillis &&
        (before == null || before.takenMillis >= sinceMillis)
    ) {
        GridEntry.Limit(sinceMillis)
    } else {
        null
    }

/** A month goes before its first item, and again after the line of a Since rule: one can show on both sides. */
internal fun monthBetween(
    before: GridEntry?,
    after: GridEntry?,
    sinceMillis: Long?,
): GridEntry? {
    val item = (after as? GridEntry.Item)?.item ?: return null
    val previous = (before as? GridEntry.Item)?.item
    if (previous != null && sameMonth(previous.takenMillis, item.takenMillis)) return null
    val outside = sinceMillis != null && item.takenMillis < sinceMillis
    return GridEntry.Month(Words.month(item.takenMillis), "${monthOf(item.takenMillis)} $outside")
}

private fun monthOf(millis: Long): YearMonth =
    YearMonth.from(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))

private fun sameMonth(
    a: Long,
    b: Long,
) = monthOf(a) == monthOf(b)
