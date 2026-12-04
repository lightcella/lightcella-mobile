package com.lightcella.app.ui.connect

import android.app.Application
import android.os.Build
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.lightcella.app.LightcellaApp
import com.lightcella.app.R
import com.lightcella.app.data.Connection
import com.lightcella.app.work.Connections
import com.lightcella.core.Contract
import com.lightcella.core.DeviceName
import com.lightcella.core.DevicePassword
import com.lightcella.core.PairingClient
import com.lightcella.core.PairingCode
import com.lightcella.core.PairingException
import com.lightcella.core.PairingLink
import com.lightcella.core.PollResult
import com.lightcella.core.RunRetries
import com.lightcella.core.ServerAddress
import com.lightcella.core.UploadClient
import com.lightcella.core.UploadException
import com.lightcella.core.lightcellaHttpClient
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException

enum class Step { START, SCAN, CODE, PASSWORD, CONFIRM, WAITING, PERMISSIONS }

/** What the connect screens show. [error] is one short line; [offerHttp] adds the http choice under it. */
data class ConnectState(
    val step: Step = Step.START,
    val busy: Boolean = false,
    @StringRes val error: Int? = null,
    /** What the (i) beside [error] says, if anything. */
    @StringRes val errorDetails: Int? = null,
    val offerHttp: Boolean = false,
    /** The server as the app will reach it, for the confirm screen. */
    val server: String? = null,
    val name: String = "",
    val check: String? = null,
    val tooMany: Boolean = false,
    /** What the user typed, given back after an error that returns to the form. */
    val typedAddress: String = "",
    val typedCode: String = "",
    /** The connection's expiry, in seconds since the epoch, once connected by pairing. */
    val expiresAt: Long? = null,
)

/**
 * The connect flow: a pairing code (scanned or typed) or a device password. The pairing in progress lives in
 * [SavedStateHandle], so the wait survives the process being killed while the user is in the browser.
 */
class ConnectViewModel(
    application: Application,
    private val saved: SavedStateHandle,
    private val io: CoroutineDispatcher,
) : AndroidViewModel(application) {
    private val app = application as LightcellaApp
    private val http =
        lightcellaHttpClient()
            .eventListener(
                object : EventListener() {
                    // A server that finished a TLS handshake speaks https: http is never offered for it again.
                    override fun secureConnectEnd(
                        call: Call,
                        handshake: Handshake?,
                    ) {
                        // On OkHttp's thread: kept here, and read into the saved state on the main thread.
                        if (handshake != null) tlsSeen = true
                    }
                },
            ).build()

    private val _state =
        MutableStateFlow(
            ConnectState(
                // Connected but not set up (back pressed on the permissions, or the app killed meanwhile): go on there
                // rather than pair again, which would make a second device password.
                step =
                    saved.get<String>(STEP)?.let(Step::valueOf)
                        ?: if ((application as LightcellaApp).credentials.exists()) Step.PERMISSIONS else Step.START,
                server = saved[SERVER],
                name =
                    saved[NAME] ?: DeviceName.clean(
                        Build.MODEL ?: application.getString(R.string.connect_default_name),
                    ),
                check = saved[CHECK],
            ),
        )
    val state: StateFlow<ConnectState> = _state

    /** The claim, check or polling in flight: leaving the step stops it, so its answer cannot take the user back. */
    private var pending: Job? = null

    /** Whether the address came from a QR or a server that already answered over https: then http is never offered. */
    private var httpsKnown: Boolean
        get() = tlsSeen || (saved[HTTPS_KNOWN] ?: false)
        set(value) {
            saved[HTTPS_KNOWN] = value
        }

    @Volatile
    private var tlsSeen = false

    /** On the main thread, after a request: a server seen speaking TLS stays known for it across a process death. */
    private fun keepTlsSeen() {
        if (tlsSeen) httpsKnown = true
    }

    init {
        if (_state.value.step == Step.WAITING) poll()
    }

    fun go(step: Step) {
        pending?.cancel()
        // A pairing that is left is dead on the server; its secret has no business staying around.
        if (step == Step.START || step == Step.CODE || step == Step.PASSWORD) {
            listOf(PAIRING_ID, POLL_SECRET, CHECK, CODE, DEADLINE).forEach { saved.remove<Any>(it) }
        }
        saved[STEP] = step.name
        _state.value = _state.value.copy(step = step, error = null, offerHttp = false, busy = false, tooMany = false)
    }

    fun back() =
        when (_state.value.step) {
            Step.START, Step.PERMISSIONS -> false
            else -> true.also { go(Step.START) }
        }

    /** False when [text] is not a Lightcella pairing link. */
    fun scanned(text: String): Boolean {
        val link = PairingLink.parse(text)
        if (link == null) {
            fail(R.string.connect_not_lightcella_qr)
            return false
        }
        httpsKnown = link.server.isHttps
        toConfirm(link.server, link.code)
        return true
    }

    fun enterCode(
        address: String,
        code: String,
        scheme: String = "https",
    ) {
        val server = ServerAddress.parse(address, scheme) ?: return fail(R.string.connect_enter_address)
        val clean = PairingCode.clean(code) ?: return fail(R.string.connect_code_shape)
        toConfirm(server, clean)
    }

    private fun toConfirm(
        server: HttpUrl,
        code: String,
    ) {
        saved[SERVER] = server.toString()
        saved[CODE] = code
        go(Step.CONFIRM)
        _state.value = _state.value.copy(server = server.toString())
    }

    fun setName(name: String) {
        saved[NAME] = name
        _state.value = _state.value.copy(name = name)
    }

    /** Checks the server, then claims the code and waits for the user to allow it on the web. */
    fun claim() {
        val server = saved.get<String>(SERVER)?.toHttpUrl() ?: return go(Step.START)
        val code = saved.get<String>(CODE) ?: return go(Step.START)
        val name = DeviceName.clean(_state.value.name).ifEmpty { app.getString(R.string.connect_default_name) }
        busy()
        pending?.cancel()
        pending =
            viewModelScope.launch {
                val client = PairingClient(server, http)
                try {
                    val claim =
                        withContext(io) {
                            when (client.contract()) {
                                Contract.SHARED -> {}

                                Contract.APP_BEHIND -> {
                                    throw UploadException.AppBehind()
                                }

                                Contract.SERVER_BEHIND -> {
                                    throw UploadException.ServerBehind()
                                }

                                Contract.NONE -> {
                                    throw PairingException.CannotPair("Not a Lightcella server")
                                }
                            }
                            client.claim(code, name)
                        }
                    keepTlsSeen()
                    saved[PAIRING_ID] = claim.pairingId
                    saved[POLL_SECRET] = claim.pollSecret
                    saved[CHECK] = claim.check
                    saved[INTERVAL] = claim.pollIntervalSeconds
                    saved[DEADLINE] = SystemClock.elapsedRealtime() + STEP_MILLIS
                    saved[STEP] = Step.WAITING.name
                    _state.value =
                        _state.value.copy(step = Step.WAITING, check = claim.check, busy = false, error = null)
                    poll()
                } catch (_: UploadException.AppBehind) {
                    fail(R.string.connect_app_behind)
                } catch (_: UploadException.ServerBehind) {
                    fail(R.string.connect_server_behind)
                } catch (_: PairingException.UnknownCode) {
                    go(Step.CODE)
                    _state.value = _state.value.copy(typedAddress = ServerAddress.shown(server), typedCode = code)
                    fail(R.string.connect_code_unknown, details = R.string.connect_code_unknown_details)
                } catch (_: PairingException) {
                    go(Step.PASSWORD)
                    _state.value = _state.value.copy(typedAddress = ServerAddress.shown(server))
                    fail(R.string.connect_cannot_pair)
                } catch (e: IOException) {
                    networkFail(e, server)
                }
            }
    }

    private fun poll() {
        val server = saved.get<String>(SERVER)?.toHttpUrl() ?: return go(Step.START)
        val claim =
            com.lightcella.core.Claim(
                saved[PAIRING_ID] ?: return go(Step.START),
                saved[POLL_SECRET] ?: return go(Step.START),
                saved[CHECK] ?: "",
                saved[INTERVAL] ?: 5L,
            )
        pending?.cancel()
        pending =
            viewModelScope.launch {
                val client = PairingClient(server, http)
                while (true) {
                    // Measured on a clock that the user cannot set and that keeps running while the phone sleeps.
                    if (SystemClock.elapsedRealtime() > (saved[DEADLINE] ?: 0L)) {
                        go(Step.START)
                        fail(R.string.connect_declined)
                        return@launch
                    }
                    val result =
                        try {
                            withContext(io) { client.poll(claim) }
                        } catch (_: PairingException.Over) {
                            go(Step.START)
                            fail(R.string.connect_declined)
                            return@launch
                        } catch (_: PairingException) {
                            go(Step.START)
                            fail(R.string.connect_cannot_pair)
                            return@launch
                        } catch (_: IOException) {
                            // A lost connection while waiting: the pairing is still there, ask again.
                            PollResult.Waiting
                        }
                    when (result) {
                        is PollResult.Approved -> {
                            connected(Connection(server.toString(), result.password, result.name, result.expiresAt))
                            return@launch
                        }

                        PollResult.TooMany -> {
                            _state.value = _state.value.copy(tooMany = true)
                        }

                        PollResult.Waiting -> {
                            _state.value = _state.value.copy(tooMany = false)
                        }
                    }
                    delay(claim.pollIntervalSeconds * 1000)
                }
            }
    }

    fun usePassword(
        address: String,
        password: String,
        scheme: String = "https",
        httpAccepted: Boolean = false,
    ) {
        val server = ServerAddress.parse(address, scheme) ?: return fail(R.string.connect_enter_address)
        val clean = password.trim()
        if (!DevicePassword.isWellFormed(clean)) return fail(R.string.connect_not_password)
        // A typed http:// address gets the warning before the password goes out unencrypted.
        if (!server.isHttps && !httpAccepted) return fail(R.string.common_not_encrypted_home)
        busy()
        pending?.cancel()
        pending =
            viewModelScope.launch {
                val client = UploadClient(server, clean, http, RunRetries())
                try {
                    withContext(io) { client.connect() }
                    connected(Connection(server.toString(), clean, "", null))
                } catch (_: UploadException.AuthRefused) {
                    fail(R.string.connect_password_refused)
                } catch (_: UploadException.NotPermitted) {
                    fail(R.string.connect_cannot_upload)
                } catch (_: UploadException.AppBehind) {
                    fail(R.string.connect_app_behind)
                } catch (_: UploadException.ServerBehind) {
                    fail(R.string.connect_server_behind)
                } catch (_: UploadException) {
                    fail(R.string.connect_not_supported)
                } catch (e: IOException) {
                    networkFail(e, server)
                }
            }
    }

    /**
     * Stores the connection at once: a password from a pairing is handed out once. Backups are scheduled once the
     * permissions are given, and the first run checks the server.
     */
    private suspend fun connected(connection: Connection) =
        // Not stopped by leaving the step: a password from a pairing is handed out once.
        withContext(NonCancellable) {
            val stored = withContext(io) { Connections.adopt(app, connection) }
            if (!stored) return@withContext fail(R.string.connect_not_saved)
            listOf(PAIRING_ID, POLL_SECRET, CHECK, CODE).forEach { saved.remove<Any>(it) }
            go(Step.PERMISSIONS)
            _state.value = _state.value.copy(server = connection.server, expiresAt = connection.expiresAt)
        }

    /** The http choice: only when nothing answered over TLS, never after a certificate error. */
    fun useHttp(
        address: String,
        code: String?,
        password: String?,
    ) {
        when {
            password != null -> {
                usePassword(address.substringAfter("://"), password, scheme = "http", httpAccepted = true)
            }

            code != null -> {
                enterCode(address.substringAfter("://"), code, scheme = "http")
            }

            else -> {
                val server = saved.get<String>(SERVER)?.toHttpUrl() ?: return
                saved[SERVER] =
                    server
                        .newBuilder()
                        .scheme("http")
                        .build()
                        .toString()
                _state.value = _state.value.copy(server = saved[SERVER], offerHttp = false, error = null)
            }
        }
    }

    private fun networkFail(
        e: IOException,
        server: HttpUrl,
    ) {
        keepTlsSeen()
        val chain = generateSequence(e as Throwable) { it.cause }
        // A name that does not match is a certificate error too, though not a failed handshake.
        val certificate =
            e is SSLPeerUnverifiedException ||
                chain.any { it is CertificateException || it is CertPathValidatorException }
        // Refused, or a handshake that never completed with a server not known to speak TLS: maybe plain http. An
        // attacker on the network can fake either, which is why the offer comes with a warning and needs a tap.
        val noTls = e is ConnectException || (e is SSLException && !certificate && !httpsKnown)
        when {
            certificate -> fail(R.string.connect_certificate)
            e is UnknownHostException -> fail(R.string.connect_not_found)
            e is SocketTimeoutException -> fail(R.string.connect_no_answer)
            noTls && server.isHttps && !httpsKnown -> fail(R.string.connect_no_tls, offerHttp = true)
            else -> fail(R.string.connect_unreachable)
        }
    }

    private fun busy() {
        _state.value = _state.value.copy(busy = true, error = null, offerHttp = false)
    }

    private fun fail(
        @StringRes message: Int,
        offerHttp: Boolean = false,
        @StringRes details: Int? = null,
    ) {
        _state.value = _state.value.copy(busy = false, error = message, errorDetails = details, offerHttp = offerHttp)
    }

    private companion object {
        const val STEP = "step"
        const val SERVER = "server"
        const val CODE = "code"
        const val NAME = "name"
        const val PAIRING_ID = "pairing_id"
        const val POLL_SECRET = "poll_secret"
        const val CHECK = "check"
        const val INTERVAL = "interval"
        const val DEADLINE = "deadline"
        const val HTTPS_KNOWN = "https_known"
        const val STEP_MILLIS = 5 * 60 * 1000L
    }
}
