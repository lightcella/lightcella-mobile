package com.lightcella.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File

class ContentHashTest {
    private class Vector(
        val name: String,
        val size: Int,
        val hash: String,
    )

    // A copy of the server's server/tests/fixtures/content_hash_vectors.json. Read with a pattern rather than a JSON
    // library, since core has none.
    private val vectorsText = File(System.getProperty("lightcella.testdata"), "content_hash_vectors.json").readText()
    private val vectors =
        Regex(""""name":\s*"(\w+)",\s*"size":\s*(\d+),\s*"hash":\s*"([0-9a-f]{64})"""")
            .findAll(vectorsText)
            .map { Vector(it.groupValues[1], it.groupValues[2].toInt(), it.groupValues[3]) }
            .toList()

    // The data the vectors were made from: byte i = i % 251.
    private fun pattern(size: Int) = ByteArray(size) { (it % 251).toByte() }

    @Test
    fun usesTheLeafSizeOfTheVectors() {
        val leafSize = Regex(""""leaf_size":\s*(\d+)""").find(vectorsText)!!.groupValues[1].toInt()
        assertEquals(leafSize, ContentHash.LEAF_SIZE)
        assertEquals(6, vectors.size)
    }

    @Test
    fun matchesTheServerVectors() {
        for (v in vectors) {
            assertEquals(v.name, v.hash, ContentHash.of(ByteArrayInputStream(pattern(v.size))))
        }
    }

    @Test
    fun givesTheSameHashWhateverThePieceSizes() {
        val v = vectors.single { it.name == "three_leaves" }
        val bytes = pattern(v.size)
        // Pieces that straddle leaf boundaries, and empty ones.
        for (piece in intArrayOf(1, 4093, ContentHash.LEAF_SIZE - 1, ContentHash.LEAF_SIZE + 7)) {
            val hash = ContentHash()
            var at = 0
            while (at < bytes.size) {
                val take = minOf(piece, bytes.size - at)
                hash.update(bytes, at, take)
                hash.update(bytes, at, 0)
                at += take
            }
            assertEquals("pieces of $piece", v.hash, hash.finish())
        }
    }
}
