package com.lightcella.core

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/**
 * A pairing code as the web app shows it (server/libs/auth/src/DevicePairing.cpp): 10 symbols from an alphabet without
 * I, O, 0 and 1, shown in groups. The server takes only the bare upper-case form.
 */
object PairingCode {
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private const val LENGTH = 10

    /** The code the server expects, from what was typed or scanned; null when it cannot be one. */
    fun clean(input: String): String? {
        // O, I, 0 and 1 are all left out of the alphabet, so there is no look-alike to map.
        val code = input.filterNot { it == '-' || it.isWhitespace() }.uppercase()
        return code.takeIf { it.length == LENGTH && it.all { c -> c in ALPHABET } }
    }

    /** Groups of 4, 4 and 2, as the web shows it. */
    fun grouped(code: String) = listOf(code.substring(0, 4), code.substring(4, 8), code.substring(8)).joinToString("-")
}

/** A scanned pairing QR: the server it came from and the code. */
class PairingLink(
    val server: HttpUrl,
    val code: String,
)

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

/** The answers of the pairing API (server/libs/app/src/controllers/PairingController.cpp). */
sealed class PairingException(
    message: String,
) : Exception(message) {
    /** 404 `unknown_code`: wrong, expired, or already claimed. */
    class UnknownCode : PairingException("Unknown or expired code")

    /** The pairing ended: declined, expired, or the password was already collected. Start over. */
    class Over : PairingException("This pairing is over")

    /** The server cannot pair: an older one, or something in front of it that answers instead. */
    class CannotPair(
        message: String,
    ) : PairingException(message)

    /** Any other refusal or failure the server reported. */
    class Failed(
        val status: Int,
        message: String,
    ) : PairingException("$status: $message")
}

/** A claimed code, waiting for the user to allow it on the web. [check] is shown on both sides. */
class Claim(
    val pairingId: Long,
    val pollSecret: String,
    val check: String,
    val pollIntervalSeconds: Long,
)

sealed class PollResult {
    object Waiting : PollResult()

    /** Allowed, but the account has 20 device passwords: one has to be deleted on the web first. */
    object TooMany : PollResult()

    /** The device password, handed out once. [expiresAt] is in seconds since the epoch, null for never. */
    class Approved(
        val password: String,
        val name: String,
        val expiresAt: Long?,
    ) : PollResult()
}

/** Client of `/api/v1/pairing/claim` and `/poll`. [http] must not follow redirects (see [lightcellaHttpClient]). */
class PairingClient(
    private val baseUrl: HttpUrl,
    private val http: Call.Factory,
) {
    /**
     * Whether a Lightcella server answers at the address: its public status names an API contract. Asked before a
     * claim, so a wrong address is told apart from a wrong code. Throws IOException when nothing answers.
     */
    fun isLightcella(): Boolean =
        http.newCall(Request.Builder().url(url("auth/status")).build()).execute().use { response ->
            response.isSuccessful && (response.jsonObject()?.int("api_contract") ?: 0) >= 1
        }

    /** Claims [code] for a phone called [name]. Throws [PairingException], or IOException when unreachable. */
    fun claim(
        code: String,
        name: String,
    ): Claim {
        val body = buildJsonObject { put("name", name) }.toString().toRequestBody(JSON)
        val request =
            Request
                .Builder()
                .url(url("pairing/claim"))
                .header("Authorization", "Bearer $code")
                .post(body)
                .build()
        return http.newCall(request).execute().use { response ->
            val json = response.jsonObject()
            when {
                response.isSuccessful && json != null -> {
                    val id = json.long("pairing_id")
                    val secret = json.string("poll_secret")
                    val check = json.string("check")?.takeIf { it.length == 4 && it.all(Char::isDigit) }
                    if (id == null || id < 1 || secret.isNullOrEmpty() || check == null) {
                        throw PairingException.CannotPair("Malformed answer to a claim")
                    }
                    Claim(id, secret, check, (json.long("poll_interval_seconds") ?: 5).coerceIn(MIN_POLL, MAX_POLL))
                }

                response.code == 404 && json?.string("code") == "unknown_code" -> {
                    throw PairingException.UnknownCode()
                }

                // A 404 without the code, a redirect, a page, a proxy's sign-in: not a server that pairs.
                json == null || response.code == 404 || response.code in 300..399 -> {
                    throw PairingException.CannotPair("No pairing here (${response.code})")
                }

                else -> {
                    throw failure(response.code, json.string("error"))
                }
            }
        }
    }

    /**
     * Asks once whether the user allowed [claim]. The caller waits [Claim.pollIntervalSeconds] between calls; a
     * request to slow down is waited for here, through [sleep].
     */
    fun poll(
        claim: Claim,
        sleep: (millis: Long) -> Unit = Thread::sleep,
    ): PollResult {
        val request =
            Request
                .Builder()
                .url(url("pairing/poll").newBuilder().addQueryParameter("id", claim.pairingId.toString()).build())
                .header("Authorization", "Bearer ${claim.pollSecret}")
                .build()
        repeat(SLOW_DOWN_RETRIES) {
            http.newCall(request).execute().use { response ->
                val json = response.jsonObject()
                when {
                    response.isSuccessful && json?.string("status") == "waiting" -> {
                        return PollResult.Waiting
                    }

                    response.isSuccessful && json?.string("status") == "approved" -> {
                        val password = json.string("password")?.takeIf(DevicePassword::isWellFormed)
                        val name = json.string("name")
                        if (password == null || name == null) throw PairingException.CannotPair("Malformed approval")
                        return PollResult.Approved(password, name, json.long("expires_at"))
                    }

                    response.code == 404 && json?.string("code") == "pairing_over" -> {
                        throw PairingException.Over()
                    }

                    response.code == 409 && json?.string("code") == "too_many" -> {
                        return PollResult.TooMany
                    }

                    response.code == 429 -> {
                        val seconds = response.header("Retry-After")?.toLongOrNull() ?: claim.pollIntervalSeconds
                        sleep(seconds.coerceIn(MIN_POLL, MAX_POLL) * 1000)
                    }

                    // A failure on the server's side (500): the pairing is still there, ask again next time.
                    response.code >= 500 -> {
                        return PollResult.Waiting
                    }

                    else -> {
                        throw failure(response.code, json?.string("error"))
                    }
                }
            }
        }
        throw IOException("The server kept asking to slow down")
    }

    private fun failure(
        status: Int,
        message: String?,
    ) = PairingException.Failed(status, message ?: "HTTP $status")

    private fun url(path: String) = baseUrl.newBuilder().addPathSegments("api/v1/$path").build()

    private companion object {
        val JSON = "application/json".toMediaType()

        // The server asks for 5 s and refuses under 3; a long interval would leave the user waiting.
        const val MIN_POLL = 5L
        const val MAX_POLL = 60L
        const val SLOW_DOWN_RETRIES = 3
    }
}
