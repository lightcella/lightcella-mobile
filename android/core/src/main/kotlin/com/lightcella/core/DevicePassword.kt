package com.lightcella.core

import java.security.MessageDigest
import java.util.Base64

/**
 * The shape of the server's device passwords (server/libs/auth/include/auth/WebDavPassword.h): `lcdav_`, 43 base64url
 * characters of randomness, then 6 that are the first 4 bytes of the SHA-256 of those 43 characters, base64url without
 * padding. Catches a typo or a wrong paste without the network; says nothing of whether the server knows the value.
 */
object DevicePassword {
    private const val PREFIX = "lcdav_"
    private const val RANDOM_CHARS = 43
    private const val CHECKSUM_CHARS = 6

    fun isWellFormed(value: String): Boolean {
        if (value.length != PREFIX.length + RANDOM_CHARS + CHECKSUM_CHARS || !value.startsWith(PREFIX)) return false
        val body = value.substring(PREFIX.length)
        if (!body.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }) return false
        val random = body.substring(0, RANDOM_CHARS)
        val digest = MessageDigest.getInstance("SHA-256").digest(random.toByteArray(Charsets.US_ASCII))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest.copyOf(4)) == body.substring(RANDOM_CHARS)
    }
}
