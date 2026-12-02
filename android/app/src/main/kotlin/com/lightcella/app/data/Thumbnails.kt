package com.lightcella.app.data

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.provider.MediaStore
import android.util.Size
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.key.Keyer
import coil3.request.Options
import coil3.size.pxOrElse
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.util.concurrent.atomic.AtomicBoolean

/** A photo or video of the media index, shown small: what Android keeps for it, not its original bytes. */
data class Thumbnail(
    val uri: Uri,
    val video: Boolean,
    /** Changes with the item ([com.lightcella.core.ScannedMedia.generation]), so an edit shows. */
    val generation: Long,
)

/**
 * Asks Android for the thumbnail of a [Thumbnail], at the size it is shown. Android keeps one per item, so this is
 * quick and reads nothing like the whole file; scrolled away, the request is cancelled.
 */
private class ThumbnailFetcher(
    private val context: Context,
    private val thumbnail: Thumbnail,
    private val options: Options,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val side = maxOf(options.size.width.pxOrElse { DEFAULT_SIDE }, options.size.height.pxOrElse { DEFAULT_SIDE })
        val signal = CancellationSignal()
        val bitmap =
            coroutineScope {
                // Either the load ends or it is stopped, never both: a stop after the end could hit the next request.
                val over = AtomicBoolean(false)
                // Android works on a request until told to stop: cancelled (scrolled away), it is told.
                val watch =
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        try {
                            awaitCancellation()
                        } finally {
                            if (over.compareAndSet(false, true)) stop(signal)
                        }
                    }
                try {
                    runInterruptible { load(side, signal) }
                } finally {
                    over.set(true)
                    watch.cancel()
                }
            } ?: throw java.io.FileNotFoundException(thumbnail.uri.toString())
        return ImageFetchResult(bitmap.asImage(), isSampled = true, dataSource = DataSource.DISK)
    }

    private fun stop(signal: CancellationSignal) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            signal.cancel()
            return
        }
        val id = ContentUris.parseId(thumbnail.uri)
        @Suppress("DEPRECATION")
        if (thumbnail.video) {
            MediaStore.Video.Thumbnails.cancelThumbnailRequest(context.contentResolver, id)
        } else {
            MediaStore.Images.Thumbnails.cancelThumbnailRequest(context.contentResolver, id)
        }
    }

    private fun load(
        side: Int,
        signal: CancellationSignal,
    ): Bitmap? {
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return resolver.loadThumbnail(thumbnail.uri, Size(side, side), signal)
        }
        val id = ContentUris.parseId(thumbnail.uri)
        @Suppress("DEPRECATION")
        return if (thumbnail.video) {
            MediaStore.Video.Thumbnails.getThumbnail(resolver, id, MediaStore.Video.Thumbnails.MINI_KIND, null)
        } else {
            MediaStore.Images.Thumbnails.getThumbnail(resolver, id, MediaStore.Images.Thumbnails.MINI_KIND, null)
        }
    }

    class Factory(
        private val context: Context,
    ) : Fetcher.Factory<Thumbnail> {
        override fun create(
            data: Thumbnail,
            options: Options,
            imageLoader: ImageLoader,
        ): Fetcher = ThumbnailFetcher(context, data, options)
    }

    private companion object {
        const val DEFAULT_SIDE = 256
    }
}

/** One entry in the memory cache per item and version: an edited item, or another under a reused id, shows anew. */
private class ThumbnailKeyer : Keyer<Thumbnail> {
    override fun key(
        data: Thumbnail,
        options: Options,
    ) = "${data.uri} ${data.generation}"
}

/** The image loader of the screens: thumbnails of the media index, kept in memory while they are shown. */
fun thumbnailLoader(context: Context): ImageLoader =
    ImageLoader
        .Builder(context)
        .components {
            add(ThumbnailFetcher.Factory(context.applicationContext))
            add(ThumbnailKeyer())
        }
        // Thumbnails come from Android's own cache: no copy of them on disk.
        .diskCache(null)
        .build()
