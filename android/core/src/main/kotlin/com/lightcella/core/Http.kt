package com.lightcella.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.util.concurrent.TimeUnit

/**
 * The base of every client that talks to a Lightcella server. Redirects are not followed, since the calls carry a
 * password and a redirect may lead it elsewhere. OkHttp's own resend after a connection failure is off: it would send
 * a whole upload again, which the retry rules of the upload client forbid.
 */
fun lightcellaHttpClient(): OkHttpClient.Builder =
    OkHttpClient
        .Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)

/** Larger answers are not the server's: none of its JSON answers to this app comes near it. */
internal const val MAX_JSON_BYTES = 64 * 1024L

/** The public path where a Lightcella server says which API contracts it serves. */
internal const val AUTH_STATUS = "auth/status"

/** How this app and a server's API contracts meet, read from its answer to [AUTH_STATUS]. */
enum class Contract {
    /** The app speaks one of the contracts the server serves. */
    SHARED,

    /** The server serves only contracts newer than the app's. */
    APP_BEHIND,

    /** The server serves only contracts older than the app's. */
    SERVER_BEHIND,

    /** No contract range: not a Lightcella server. */
    NONE,
}

/**
 * The contracts this app speaks. A server raises its own max when it breaks the API, and serves the old contract
 * beside the new one for a while; this app raises its min when it drops the code for an old one.
 */
private val APP_CONTRACTS = 1..1

internal fun Response.contract(app: IntRange = APP_CONTRACTS): Contract {
    if (!isSuccessful) return Contract.NONE
    val range = jsonObject()?.obj("api_contract") ?: return Contract.NONE
    val min = range.int("min") ?: return Contract.NONE
    val max = range.int("max") ?: return Contract.NONE
    return when {
        min < 1 || max < min -> Contract.NONE
        app.last < min -> Contract.APP_BEHIND
        app.first > max -> Contract.SERVER_BEHIND
        else -> Contract.SHARED
    }
}

/** The body as a JSON object; null when it is not one or is over [MAX_JSON_BYTES]. Consumes the body. */
internal fun Response.jsonObject(): JsonObject? {
    val source = body.source()
    if (source.request(MAX_JSON_BYTES + 1)) return null
    return try {
        Json.parseToJsonElement(source.readUtf8()) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    }
}

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

internal fun JsonObject.primitive(key: String): JsonPrimitive? =
    (this[key] as? JsonPrimitive)?.takeUnless {
        it is JsonNull
    }

internal fun JsonObject.string(key: String): String? = primitive(key)?.takeIf { it.isString }?.content

internal fun JsonObject.long(key: String): Long? = primitive(key)?.takeUnless { it.isString }?.longOrNull

internal fun JsonObject.int(key: String): Int? = primitive(key)?.takeUnless { it.isString }?.intOrNull

/**
 * Makes [http]'s calls one at a time, as [UploadClient] does, so that another thread can end the one in flight with
 * [cancel]. A call made once [isStopped] returns true is cancelled before it starts, so a stop that falls between two
 * requests is not lost either. A cancelled call fails with an IOException.
 */
class StoppableCalls(
    private val http: Call.Factory,
    private val isStopped: () -> Boolean,
) : Call.Factory {
    @Volatile
    private var current: Call? = null

    // Published before the stop is looked at: whoever stops sets it first and cancels after, so one side sees the other.
    override fun newCall(request: Request): Call =
        http.newCall(request).also {
            current = it
            if (isStopped()) it.cancel()
        }

    fun cancel() {
        current?.cancel()
    }
}
