package com.lightcella.core

import java.io.IOException
import java.io.InputStream

/**
 * Reads an item's original bytes. Opening or reading may throw IOException, SecurityException or
 * UnsupportedOperationException: the item is gone, its volume is not mounted, or access to it was refused.
 */
fun interface MediaReader {
    fun open(media: ScannedMedia): InputStream
}

/**
 * The device could not hand over an item's bytes. An IOException so that it passes through the HTTP client, which
 * reads the file while sending it, but never a failure of the network: that is any other one.
 */
class MediaReadException(
    cause: Exception,
) : IOException(cause.toString(), cause)
