package com.lightcella.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What `GET /api/v1/capabilities` says a client has to keep to. Sizes are in bytes. */
class ServerInfo(
    val serverVersion: String,
    val maxFileSize: Long,
    /** Files up to this size go in one request; larger ones in an upload session. */
    val maxSingleRequestSize: Long,
    val chunkSize: Int,
    val checkMaxHashes: Int,
    /** Lowercase, with the dot: ".jpg". */
    val extensions: Set<String>,
    /** What the server has added to the upload API since version 1, by name. Unknown names are ignored. */
    val features: Set<String>,
) {
    fun accepts(filename: String): Boolean {
        val dot = filename.lastIndexOf('.')
        return dot >= 0 && filename.substring(dot).lowercase() in extensions
    }

    companion object {
        const val API_VERSION = 1
        const val CONTENT_HASH_ALGORITHM = "sha256-leaves"

        // Upper bounds on what the server may ask for. A part or a whole file is a request that starts again from
        // its first byte when the connection drops, and a batch of hashes is one request too.
        private const val MAX_CHUNK = 16 * 1024 * 1024L
        private const val MAX_SINGLE_REQUEST = 16 * 1024 * 1024L
        private const val MAX_CHECK_HASHES = 100

        // The kinds of `extensions` to back up. Sidecars (.xmp) are not photos or videos, and a phone has none.
        private val MEDIA_KINDS = listOf("image", "raw", "video")

        /** Null when [json] lacks a limit, has one that is not positive, or names an API or hash this app lacks. */
        fun parse(json: JsonObject): ServerInfo? {
            if (json.obj("api")?.int("upload") != API_VERSION) return null
            val hash = json.obj("content_hash") ?: return null
            if (hash.string("algorithm") != CONTENT_HASH_ALGORITHM ||
                hash.long("leaf_size") != ContentHash.LEAF_SIZE.toLong()
            ) {
                return null
            }
            val upload = json.obj("upload") ?: return null
            val maxFileSize = upload.long("max_file_size")?.takeIf { it > 0 } ?: return null
            val single = upload.long("max_single_request_size")?.takeIf { it > 0 } ?: return null
            val maxChunk = upload.long("max_chunk_size")?.takeIf { it > 0 } ?: return null
            val recommendedChunk = upload.long("recommended_chunk_size")?.takeIf { it > 0 } ?: return null
            val checkMaxHashes = upload.long("check_max_hashes")?.takeIf { it > 0 } ?: return null
            val extensions = json.obj("extensions") ?: return null
            return ServerInfo(
                serverVersion = json.string("server_version").orEmpty(),
                maxFileSize = maxFileSize,
                maxSingleRequestSize = minOf(single, MAX_SINGLE_REQUEST),
                chunkSize = minOf(recommendedChunk, maxChunk, MAX_CHUNK).toInt(),
                checkMaxHashes = minOf(checkMaxHashes, MAX_CHECK_HASHES.toLong()).toInt(),
                extensions = MEDIA_KINDS.flatMap { strings(extensions[it]) }.map { it.lowercase() }.toSet(),
                features = strings(json["features"]).toSet(),
            )
        }

        private fun strings(element: Any?): List<String> =
            (element as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
    }
}
