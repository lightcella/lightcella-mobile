package com.lightcella.core

import java.io.IOException
import java.io.InputStream

/**
 * Reads an item's original bytes, and knows whether the item still exists. Opening or reading may throw
 * IOException, SecurityException or UnsupportedOperationException: the item is gone, its volume is not mounted, or
 * access to it was refused.
 */
fun interface MediaReader {
    fun open(media: ScannedMedia): InputStream

    /**
     * The ids of those of [items] the device no longer lists: deleted for good. Not those on a volume that is not
     * mounted. A reader that cannot tell says none.
     */
    fun gone(items: List<ScannedMedia>): Set<Long> = emptySet()

    /** Whether [volume] is mounted. Files on one that is not are left waiting: reading them would only fail. */
    fun mounted(volume: String): Boolean = true
}

/**
 * The device could not hand over an item's bytes. An IOException so that it passes through the HTTP client, which
 * reads the file while sending it, but never a failure of the network: that is any other one.
 */
class MediaReadException(
    cause: Exception,
) : IOException(cause.toString(), cause)
