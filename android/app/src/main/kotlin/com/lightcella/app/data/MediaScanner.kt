package com.lightcella.app.data

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.MediaStore
import com.lightcella.core.BackupStore
import com.lightcella.core.MediaReader
import com.lightcella.core.MediaSync
import com.lightcella.core.ScannedMedia
import java.io.IOException
import java.io.InputStream

/**
 * Lists the photos and videos in MediaStore and opens their original bytes.
 *
 * Column names are written out where the constant came in a later API than the minimum: the columns themselves are
 * older (`datetaken`, `bucket_id` and `bucket_display_name` are in the files table on Android 8).
 */
class MediaScanner(
    private val context: Context,
) : MediaReader {
    /** Android 11+ numbers each change. Before, what changed is found by the dates an item was added and modified. */
    val generations = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    /** Changes when MediaStore is rebuilt, after which ids and generations start over. */
    fun indexVersion(): String =
        if (Build.VERSION.SDK_INT >=
            Build.VERSION_CODES.Q
        ) {
            MediaStore.getVersion(context)
        } else {
            ""
        }

    /** Brings [store] in step with the media index, as of [nowSeconds]. */
    fun sync(
        store: BackupStore,
        nowSeconds: Long,
    ) {
        val sync = MediaSync(store, indexVersion(), generations, nowSeconds)
        sync.sync(mountedVolumes(), ::scan)
        sync.forgetGone(this)
    }

    /** Below Android 10, the phone's own storage and the SD cards in, named as [legacyVolume] names them. */
    fun mountedVolumes(): Set<String> =
        if (Build.VERSION.SDK_INT >=
            Build.VERSION_CODES.Q
        ) {
            MediaStore.getExternalVolumeNames(context)
        } else {
            context
                .getSystemService(StorageManager::class.java)
                .storageVolumes
                .filter { it.state == Environment.MEDIA_MOUNTED || it.state == Environment.MEDIA_MOUNTED_READ_ONLY }
                .mapNotNullTo(HashSet()) { if (it.isPrimary) LEGACY_VOLUME else it.uuid?.lowercase() }
        }

    /**
     * The items whose generation is above [changedSince]: all of them for 0. Without [generations], the items added or
     * modified in that second or after, with the modification date as their generation.
     */
    fun scan(changedSince: Long): List<ScannedMedia> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            mountedVolumes().flatMap { scanVolume(it, changedSince) }
        } else {
            // One index for every volume.
            scanVolume(LEGACY_VOLUME, changedSince)
        }

    private fun scanVolume(
        volume: String,
        changedSince: Long,
    ): List<ScannedMedia> {
        val generation = if (generations) "generation_modified" else MediaStore.MediaColumns.DATE_MODIFIED
        val columns =
            arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.MediaColumns.DATE_ADDED,
                "datetaken",
                "bucket_id",
                "bucket_display_name",
                MediaStore.Files.FileColumns.MEDIA_TYPE,
                generation,
                // "DCIM/Camera/" on Android 10+; the file's full path before.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) MediaStore.MediaColumns.RELATIVE_PATH else "_data",
            ) +
                if (Build.VERSION.SDK_INT >=
                    Build.VERSION_CODES.R
                ) {
                    arrayOf(MediaStore.MediaColumns.IS_TRASHED)
                } else {
                    emptyArray()
                }
        // On Android 10+ MediaStore leaves out items still being written (a video being recorded), and trashed ones
        // unless asked for: on Android 11+ they are, since moving an item to the trash changes its generation.
        // By date, the second of the last listing again: an item written later in that second has the same date. A file
        // copied with its old modification date is found by when it was added.
        val changed =
            if (generations) {
                "$generation > ?"
            } else {
                "($generation >= ? OR ${MediaStore.MediaColumns.DATE_ADDED} >= ?)"
            }
        val selection = "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?, ?) AND $changed"
        val args =
            arrayOf(
                MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
                    .toString(),
                MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                    .toString(),
                changedSince.toString(),
            ) + if (generations) emptyArray() else arrayOf(changedSince.toString())
        val items = mutableListOf<ScannedMedia>()
        val now = System.currentTimeMillis() / 1000
        val uri = MediaStore.Files.getContentUri(volume)
        val cursor =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val query =
                    Bundle().apply {
                        putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                        putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
                        putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                    }
                context.contentResolver.query(uri, columns, query, null)
            } else {
                context.contentResolver.query(uri, columns, selection, args, null)
            }
        // Not an empty listing: a full one would take every record of the volume for deleted.
        if (cursor == null) throw IOException("MediaStore did not answer for $volume")
        cursor.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                val path = c.getString(10)
                val modified = c.getLong(3)
                val takenMillis = if (c.isNull(5) || c.getLong(5) <= 0) c.getLong(4) * 1000 else c.getLong(5)
                items +=
                    ScannedMedia(
                        mediaId = c.getLong(0),
                        volume = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) volume else legacyVolume(path),
                        folderId = c.getLong(6),
                        folderName = c.getString(7),
                        video = c.getInt(8) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO,
                        name = name,
                        mtimeSeconds = modified,
                        takenMillis = takenMillis,
                        // A date ahead of the clock would hide what comes after it until then.
                        generation = if (generations) c.getLong(9) else minOf(c.getLong(9), now),
                        scannedSize = c.getLong(2),
                        folderPath = path?.let(::folderPath),
                        trashed = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && c.getInt(11) == 1,
                    )
            }
        }
        return items
    }

    override fun open(media: ScannedMedia): InputStream {
        var uri = uriOf(media)
        // Without this, Android 10+ removes the location from what it hands over.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
        ) {
            uri = MediaStore.setRequireOriginal(uri)
        }
        return context.contentResolver.openInputStream(uri) ?: throw java.io.FileNotFoundException(uri.toString())
    }

    override fun mounted(volume: String) = volume in mountedVolumes()

    override fun gone(items: List<ScannedMedia>): Set<Long> {
        val mounted = mountedVolumes()
        val gone = HashSet<Long>()
        for ((volume, onVolume) in items.filter { it.volume in mounted }.groupBy { it.volume }) {
            val volumeName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) volume else LEGACY_VOLUME
            val uri = MediaStore.Files.getContentUri(volumeName)
            for (chunk in onVolume.chunked(IDS_PER_QUERY)) {
                val ids = chunk.map { it.mediaId }
                val listed = listed(uri, ids) ?: continue
                gone += ids.filter { it !in listed }
            }
        }
        return gone
    }

    /** Which of [ids] the index lists; null when it cannot be read, which says nothing of them. */
    private fun listed(
        uri: Uri,
        ids: List<Long>,
    ): Set<Long>? =
        try {
            val selection = "${MediaStore.MediaColumns._ID} IN (${ids.joinToString { "?" }})"
            val args = ids.map { it.toString() }.toTypedArray()
            context.contentResolver
                .query(uri, arrayOf(MediaStore.MediaColumns._ID), selection, args, null)
                ?.use { c -> buildSet { while (c.moveToNext()) add(c.getLong(0)) } }
        } catch (_: RuntimeException) {
            null
        }

    private fun uriOf(media: ScannedMedia): Uri = uriOf(media.volume, media.video, media.mediaId)

    companion object {
        /** Whether the original bytes can be read, location included; always below Android 10, which has no such permission. */
        fun canReadLocation(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
                context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) ==
                PackageManager.PERMISSION_GRANTED

        /** Whether the photos and videos can be read: all of them, not a selection the user picked. */
        fun canRead(context: Context): Boolean =
            permissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

        /** What reading the photos and videos takes on this Android version. */
        val permissions =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
            } else {
                listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
            }

        const val LEGACY_VOLUME = "external"

        /** Ids in one query: SQLite takes 999 variables. */
        private const val IDS_PER_QUERY = 500

        /** The content URI of an item of the media index. */
        fun uriOf(
            volume: String,
            video: Boolean,
            mediaId: Long,
        ): Uri {
            val name = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) volume else LEGACY_VOLUME
            val base =
                if (video) MediaStore.Video.Media.getContentUri(name) else MediaStore.Images.Media.getContentUri(name)
            return ContentUris.withAppendedId(base, mediaId)
        }

        /**
         * The volume of a file below Android 10, from its full path: [LEGACY_VOLUME] for the phone's own storage, as
         * before, and an SD card's id in lower case, as Android 10+ names it ("/storage/1A2B-3C4D/..." is "1a2b-3c4d").
         */
        fun legacyVolume(path: String?): String =
            path
                ?.let { Regex("^/storage/([^/]+)/").find(it)?.groupValues?.get(1) }
                ?.takeIf { it != "emulated" && it != "self" }
                ?.lowercase()
                ?: LEGACY_VOLUME

        /**
         * "DCIM/Camera" from a relative path ("DCIM/Camera/") or, before Android 10, from a file's full path
         * ("/storage/emulated/0/DCIM/Camera/IMG_1.jpg", "/storage/1A2B-3C4D/DCIM/Camera/IMG_1.jpg").
         */
        fun folderPath(column: String): String =
            if (column.startsWith("/")) {
                column
                    .substringBeforeLast('/')
                    .replace(Regex("^/storage/(emulated/\\d+|[^/]+)/?"), "")
            } else {
                column.trimEnd('/')
            }
    }
}
