package com.lightcella.core

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Server addresses as the user types them. */
object ServerAddress {
    /**
     * The server for [input]: an address without a scheme is tried with https. Null when it is not a web address, or
     * carries a user name, a query or a fragment.
     */
    fun parse(
        input: String,
        scheme: String = "https",
    ): HttpUrl? {
        val text = input.trim().trimEnd('/')
        if (text.isEmpty() || text.any { it.isWhitespace() }) return null
        val withScheme = if ("://" in text) text else "$scheme://$text"
        val url = withScheme.toHttpUrlOrNull() ?: return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null ||
            url.fragment != null
        ) {
            return null
        }
        return url.newBuilder().encodedPath(url.encodedPath.trimEnd('/') + "/").build()
    }

    /** [server] as a person would type it: no scheme or port when they are https's own. */
    fun shown(server: HttpUrl): String =
        if (server.isHttps && server.port == 443) server.host else server.toString().removeSuffix("/")
}
