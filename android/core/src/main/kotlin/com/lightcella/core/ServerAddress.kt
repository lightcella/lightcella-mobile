package com.lightcella.core

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Server addresses as the user types them, and the QR the web app shows. */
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

    /**
     * The QR of the web's *Add a phone*: `<server>/pair#<code>`, where the server is the web app's own origin, https or
     * http. An http one gets the warning on the confirm screen.
     */
    fun parsePairingLink(text: String): PairingLink? {
        val url = text.trim().toHttpUrlOrNull() ?: return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null) return null
        if (url.pathSegments.lastOrNull() != "pair") return null
        val fragment = url.fragment ?: return null
        // The fragment is the bare code, as the web writes it; a cleaned-up variant would mean someone else made it.
        val code = PairingCode.clean(fragment)?.takeIf { it == fragment } ?: return null
        val base =
            url
                .newBuilder()
                .fragment(null)
                .removePathSegment(url.pathSize - 1)
                .build()
        return PairingLink(base.newBuilder().encodedPath(base.encodedPath.trimEnd('/') + "/").build(), code)
    }

    /** The name the server will take: trimmed, without control or direction characters, at most 64 bytes of UTF-8. */
    fun deviceName(input: String): String {
        val plain = input.filterNot { it.isISOControl() || it in INVISIBLE || it in '‪'..'‮' || it in '⁠'..'⁯' }.trim()
        var end = plain.length
        while (plain.substring(0, end).toByteArray(Charsets.UTF_8).size > 64) {
            end--
            // Not between the two halves of a surrogate pair.
            if (end > 0 && Character.isHighSurrogate(plain[end - 1])) end--
        }
        return plain.substring(0, end).trim()
    }

    private const val INVISIBLE = "؜​‎‏­  ᠎ㅤﾠ￹￺￻﻿"
}
