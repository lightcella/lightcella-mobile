package com.lightcella.core

import java.io.InputStream
import java.security.MessageDigest

/**
 * The server's content hash, `sha256-leaves`: the file is cut into leaves of [LEAF_SIZE] bytes (the last one shorter),
 * and the hash is the SHA-256 of their SHA-256 digests joined in order, as 64 lowercase hex characters. An empty file
 * has no leaves. The server checks it against its own computation of the same hash, and uses it to find files it
 * already has.
 *
 * Bytes are fed in pieces of any size, and memory use is two digest states whatever the file size. Not thread safe.
 */
class ContentHash {
    private val leaf = MessageDigest.getInstance("SHA-256")
    private val root = MessageDigest.getInstance("SHA-256")
    private var inLeaf = 0

    fun update(
        bytes: ByteArray,
        offset: Int = 0,
        length: Int = bytes.size,
    ) {
        var at = offset
        val end = offset + length
        while (at < end) {
            val take = minOf(end - at, LEAF_SIZE - inLeaf)
            leaf.update(bytes, at, take)
            inLeaf += take
            at += take
            if (inLeaf == LEAF_SIZE) closeLeaf()
        }
    }

    /** The hash of everything fed so far. The object cannot be used after. */
    fun finish(): String {
        // A file that ends on a leaf boundary has no empty leaf after it.
        if (inLeaf > 0) closeLeaf()
        return root.digest().toHex()
    }

    private fun closeLeaf() {
        root.update(leaf.digest())
        inLeaf = 0
    }

    companion object {
        const val LEAF_SIZE = 4 * 1024 * 1024

        /** Reads [input] to its end. Does not close it. */
        fun of(input: InputStream): String {
            val hash = ContentHash()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) return hash.finish()
                hash.update(buffer, 0, read)
            }
        }
    }
}

private fun ByteArray.toHex(): String {
    val digits = "0123456789abcdef"
    val out = StringBuilder(size * 2)
    for (b in this) {
        val v = b.toInt() and 0xff
        out.append(digits[v shr 4]).append(digits[v and 0xf])
    }
    return out.toString()
}
