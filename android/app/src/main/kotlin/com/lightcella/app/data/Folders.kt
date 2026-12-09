package com.lightcella.app.data

import com.lightcella.core.BackupState
import com.lightcella.core.Pick

/** A folder as the screens list it. */
class Folder(
    val id: Long,
    val name: String,
    /** Where it is on its volume ("DCIM/Camera"); empty when unknown. */
    val path: String,
    /** On a removable volume, such as an SD card. */
    val removable: Boolean,
    val items: Int,
    val backedUp: Int,
    /** Of [items], those the folder's rule takes in. */
    val included: Int = items,
    /** The size of all [items], and of the [included] ones, as the phone lists them. */
    val bytes: Long = 0,
    val includedBytes: Long = 0,
    /** Its latest photo or video, to show beside its name; null only where a folder is made up, as in previews. */
    val cover: Thumbnail? = null,
)

/** A photo or video of a folder as its screen shows it. */
class FolderItem(
    val id: Long,
    val thumbnail: Thumbnail,
    val takenMillis: Long,
    val state: BackupState,
    val pick: Pick?,
)

/** A window of a folder's items, newest first, and how many items it has in all. */
class FolderPage(
    val total: Int,
    val items: List<FolderItem>,
)

/** How many items of a folder wait, failed or were picked by hand. */
class FolderCounts(
    val waiting: Int,
    val failed: Int,
    val picked: Int,
)

/** What a selection says of its folder, in one read. */
class SelectionFacts(
    /** The items deleted in the web app with no upload again. */
    val blocked: List<Long>,
    /** Whether one was set by hand. */
    val picked: Boolean,
    /** The ids that are no longer in the folder. */
    val gone: Set<Long>,
)
