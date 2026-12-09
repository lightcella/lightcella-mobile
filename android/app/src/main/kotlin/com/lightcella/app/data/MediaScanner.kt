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
        // The same volumes for the whole listing: what is dropped as gone is judged by them.
        val volumes = mountedVolumes()
        sync.sync(
            volumes,
            startGeneration(volumes, nowSeconds),
        ) { since, after, limit -> scanPage(since, after, limit, volumes) }
        sync.forgetGone(this)
    }

    /**
     * Where the generations stood before the listing began: items changed while it goes on come above it, so the next
     * listing sees them even when a later page holds a newer one. Below Android 11, which has none, the clock then.
     */
    private fun startGeneration(
        volumes: Set<String>,
        nowSeconds: Long,
    ): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // A volume that went away since it was listed is a listing that failed, as when its query does. The volumes
            // share one counter (docs/adr/0002-photo-identity.md): the highest is the one they all stand at.
            try {
                volumes.maxOfOrNull { MediaStore.getGeneration(context, it) } ?: 0
            } catch (e: RuntimeException) {
                throw IOException("MediaStore did not give its generation: $e", e)
            }
        } else {
            nowSeconds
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
     * modified in that second or after, with the modification date as their generation. All of them at once: for
     * what may be large, walk it with [scanPage].
     */
    fun scan(changedSince: Long): List<ScannedMedia> {
        val volumes = mountedVolumes()
        val found = mutableListOf<ScannedMedia>()
        while (true) {
            val page = scanPage(changedSince, found.lastOrNull()?.mediaId ?: 0, PAGE, volumes)
            if (page.isEmpty()) return found
            found += page
        }
    }

    /**
     * The first [limit] items of [scan] with a media id above [afterId], by media id. The volumes are paged together,
     * which takes media ids to be unique across them: an id held on two volumes is skipped at a page boundary. The
     * database makes the same assumption, with the media id as the key of a record.
     */
    fun scanPage(
        changedSince: Long,
        afterId: Long,
        limit: Int,
        volumes: Set<String> = mountedVolumes(),
    ): List<ScannedMedia> {
        // One index for every volume below Android 10.
        val listed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) volumes else setOf(LEGACY_VOLUME)
        // The first [limit] of the volumes together are among the first [limit] of each.
        val found = listed.flatMap { scanVolume(it, changedSince, afterId, limit) }
        return found.sortedBy { it.mediaId }.take(limit)
    }

    /** The first [limit] items of [volume] above [afterId]; an empty list only at the end of the index. */
    private fun scanVolume(
        volume: String,
        changedSince: Long,
        afterId: Long,
        limit: Int,
    ): List<ScannedMedia> {
        val items = ArrayList<ScannedMedia>()
        var after = afterId
        // Rows that are left out (no name) do not end the listing: a page that was all of them is followed by the next.
        while (items.size < limit) {
            val rows = readRows(volume, changedSince, after, limit)
            items += rows.items
            if (rows.read < limit) break
            after = rows.lastId
        }
        return items.take(limit)
    }

    /** What one query of up to [limit] rows gave: the [items] kept, how many rows were [read], and the last row's id. */
    private class Rows(
        val items: List<ScannedMedia>,
        val read: Int,
        val lastId: Long,
    )

    private fun readRows(
        volume: String,
        changedSince: Long,
        afterId: Long,
        limit: Int,
    ): Rows {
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
        val selection =
            "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?, ?) AND $changed AND ${MediaStore.MediaColumns._ID} > ?"
        val args =
            arrayOf(
                MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
                    .toString(),
                MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                    .toString(),
                changedSince.toString(),
            ) + (if (generations) emptyArray() else arrayOf(changedSince.toString())) + afterId.toString()
        val items = mutableListOf<ScannedMedia>()
        var read = 0
        var lastId = afterId
        val now = System.currentTimeMillis() / 1000
        val uri = MediaStore.Files.getContentUri(volume)
        val cursor =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val query =
                    Bundle().apply {
                        putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                        putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
                        putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                        putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.MediaColumns._ID))
                        putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_ASCENDING)
                        putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
                    }
                context.contentResolver.query(uri, columns, query, null)
            } else {
                // No LIMIT in the sort order: Android 10+ providers refuse one there. The rows read are capped below,
                // but the provider still counts the rows after them, so a full listing here takes longer than the
                // number of pages alone says (not measured).
                context.contentResolver.query(uri, columns, selection, args, MediaStore.MediaColumns._ID)
            }
        // Not an empty listing: a full one would take every record of the volume for deleted.
        if (cursor == null) throw IOException("MediaStore did not answer for $volume")
        cursor.use { c ->
            // Whatever the provider does with the limit, no more than that are read.
            while (read < limit && c.moveToNext()) {
                read++
                lastId = c.getLong(0)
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
        return Rows(items, read, lastId)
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
        private const val PAGE = 1000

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
