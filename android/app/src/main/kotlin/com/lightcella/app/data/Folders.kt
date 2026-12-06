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
