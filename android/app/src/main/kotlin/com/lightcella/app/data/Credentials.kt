package com.lightcella.app.data

import android.annotation.SuppressLint
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import org.json.JSONObject
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The server this phone backs up to, and the device password it was given. */
data class Connection(
    /** With a trailing slash: "https://photos.example/". */
    val server: String,
    val password: String,
    /** The name the password has on the server. */
    val name: String,
    /** Seconds since the epoch; null for never. */
    val expiresAt: Long?,
) {
    // Never the password, should this end up in a log or a crash report.
    override fun toString() = "Connection($server, $name)"

    /** Changes when the server or the password does. Not secret: a hash of both. */
    val id: String
        get() =
            java.security.MessageDigest
                .getInstance("SHA-256")
                .digest("$server\n$password".toByteArray())
                .take(8)
                .joinToString("") { "%02x".format(it) }
}

/**
 * Keeps the [Connection] sealed with AES-GCM under a key that never leaves the Android Keystore. A phone restored from
 * a backup has no such key, which is why the app is left out of backups altogether.
 */
class Credentials(
    context: Context,
) {
    private val prefs = context.getSharedPreferences("credentials", Context.MODE_PRIVATE)

    /** Whether a connection is stored, without the Keystore: cheap enough for the main thread. */
    fun exists(): Boolean = prefs.contains(KEY)

    /** Null when none is stored, or the Keystore cannot open it now (some fail now and then). */
    fun load(): Connection? {
        val sealed = prefs.getString(KEY, null) ?: return null
        return try {
            val bytes = Base64.decode(sealed, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            // Never a new key here: one that is not found now and then would replace the key the connection needs.
            cipher.init(Cipher.DECRYPT_MODE, storedKey() ?: return null, GCMParameterSpec(128, bytes, 0, IV_BYTES))
            val json = JSONObject(String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES), Charsets.UTF_8))
            Connection(
                server = json.getString("server"),
                password = json.getString("password"),
                name = json.getString("name"),
                expiresAt = if (json.isNull("expires_at")) null else json.getLong("expires_at"),
            )
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: org.json.JSONException) {
            null
        } catch (_: java.security.ProviderException) {
            null
        } catch (_: java.io.IOException) {
            null
        } catch (_: IllegalStateException) {
            null
        }
    }

    /**
     * Written to disk before it returns: a password from a pairing is handed out once, and lost for good if the app
     * stops before it is stored. False when it could not be written.
     */
    fun save(connection: Connection): Boolean {
        val json =
            JSONObject()
                .put("server", connection.server)
                .put("password", connection.password)
                .put("name", connection.name)
                .put("expires_at", connection.expiresAt ?: JSONObject.NULL)
        // Some Keystores fail now and then; the caller says so instead of the app crashing.
        val sealed =
            try {
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.ENCRYPT_MODE, key())
                cipher.iv + cipher.doFinal(json.toString().toByteArray(Charsets.UTF_8))
            } catch (_: GeneralSecurityException) {
                return false
            } catch (_: java.security.ProviderException) {
                return false
            }

        // The KTX edit {} drops commit()'s answer, which is the point here.
        @SuppressLint("UseKtx")
        val written = prefs.edit().putString(KEY, Base64.encodeToString(sealed, Base64.NO_WRAP)).commit()
        return written
    }

    fun clear() {
        prefs.edit { remove(KEY) }
    }

    private fun storedKey(): SecretKey? =
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(ALIAS, null) as? SecretKey

    private fun key(): SecretKey {
        storedKey()?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec
                .Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val KEY = "connection"
        const val ALIAS = "lightcella-connection"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}
