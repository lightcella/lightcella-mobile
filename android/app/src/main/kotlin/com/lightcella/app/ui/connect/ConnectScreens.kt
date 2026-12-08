package com.lightcella.app.ui.connect

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lightcella.app.R
import com.lightcella.app.data.MediaScanner
import com.lightcella.app.ui.common.DialogButton
import com.lightcella.app.ui.common.ErrorLine
import com.lightcella.app.ui.common.Glyphs
import com.lightcella.app.ui.common.LinkButton
import com.lightcella.app.ui.common.Muted
import com.lightcella.app.ui.common.Page
import com.lightcella.app.ui.common.PrimaryButton
import com.lightcella.app.ui.common.SecondaryButton
import com.lightcella.app.ui.common.SectionLabel
import com.lightcella.app.ui.common.StatusCard
import com.lightcella.app.ui.common.Tone
import com.lightcella.app.ui.common.Words
import com.lightcella.app.ui.common.openAppSettings
import com.lightcella.core.DevicePassword
import okhttp3.HttpUrl.Companion.toHttpUrl

/** The connect flow, one screen per [Step]. [onDone] once the phone is connected and the permissions asked. */
@Suppress("ComposeViewModelForwarding")
// Each step's screen is a thin adapter that turns the model into callbacks for its stateless *Content.
@Composable
fun ConnectFlow(
    model: ConnectViewModel,
    onDone: () -> Unit,
) {
    val state by model.state.collectAsStateWithLifecycle()
    BackHandler(enabled = state.step != Step.START && state.step != Step.PERMISSIONS) { model.back() }
    when (state.step) {
        Step.START -> {
            StartScreen(state, model)
        }

        Step.SCAN -> {
            ScanScreen(
                onCode = model::scanned,
                onBack = { model.go(Step.START) },
                onEnterCode = { model.go(Step.CODE) },
                error = state.error,
            )
        }

        Step.CODE -> {
            CodeScreen(state, model)
        }

        Step.PASSWORD -> {
            PasswordScreen(state, model)
        }

        Step.CONFIRM -> {
            ConfirmScreen(state, model)
        }

        Step.WAITING -> {
            WaitingScreen(state, model)
        }

        Step.PERMISSIONS -> {
            PermissionsScreen(state, onDone)
        }
    }
}

@Composable
private fun StartScreen(
    state: ConnectState,
    model: ConnectViewModel,
) = StartContent(state.error, onScan = { model.go(Step.SCAN) }, onCode = { model.go(Step.CODE) }) {
    model.go(Step.PASSWORD)
}

/** The first screen: what the app does, where to start in the web app, and the three ways to connect. */
@Composable
fun StartContent(
    @StringRes error: Int?,
    onScan: () -> Unit,
    onCode: () -> Unit,
    modifier: Modifier = Modifier,
    onPassword: () -> Unit,
) {
    Page(
        "",
        modifier = modifier,
        bottom = {
            PrimaryButton(stringResource(R.string.connect_scan), onScan)
            SecondaryButton(stringResource(R.string.connect_enter_code), onCode)
            LinkButton(stringResource(R.string.connect_use_password), onClick = onPassword)
        },
    ) {
        Image(
            painterResource(R.drawable.ic_launcher_foreground),
            contentDescription = null,
            modifier =
                Modifier
                    .padding(top = 24.dp)
                    .size(88.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(22.dp)),
        )
        Text(
            stringResource(R.string.connect_start_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() },
        )
        Text(stringResource(R.string.connect_start_text))
        Muted(stringResource(R.string.connect_start_where))
        ErrorLine(error?.let { stringResource(it) })
    }
}

@Composable
private fun CodeScreen(
    state: ConnectState,
    model: ConnectViewModel,
) {
    var address by rememberSaveable { mutableStateOf(state.typedAddress) }
    var code by rememberSaveable { mutableStateOf(state.typedCode) }
    val canContinue = address.isNotBlank() && code.isNotBlank()
    SecureWindow()
    Page(stringResource(R.string.connect_enter_code), onBack = { model.go(Step.START) }) {
        AddressField(address) { address = it }
        OutlinedTextField(
            value = code,
            onValueChange = { code = it.take(14) },
            label = { Text(stringResource(R.string.connect_code)) },
            singleLine = true,
            keyboardOptions =
                KeyboardOptions(
                    capitalization = KeyboardCapitalization.Characters,
                    keyboardType = KeyboardType.Ascii,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done,
                ),
            keyboardActions = KeyboardActions(onDone = { if (canContinue) model.enterCode(address, code) }),
            modifier = Modifier.fillMaxWidth(),
        )
        StateError(state)
        PrimaryButton(
            stringResource(R.string.connect_continue),
            { model.enterCode(address, code) },
            enabled = canContinue,
        )
    }
}

@Composable
private fun PasswordScreen(
    state: ConnectState,
    model: ConnectViewModel,
) {
    var address by rememberSaveable { mutableStateOf(state.typedAddress) }
    // Not saved across process death: a password is not written to the saved state.
    val password = remember { TextFieldState() }
    SecureWindow()
    // A typed http:// address: the warning shows as it is typed, and Connect is the consent.
    val typedHttp = address.trim().startsWith("http://", ignoreCase = true)
    val canConnect = address.isNotBlank() && password.text.isNotBlank() && !state.busy
    val connect = { model.usePassword(address, password.text.toString(), httpAccepted = typedHttp) }
    Page(
        stringResource(R.string.connect_use_password),
        onBack = { model.go(Step.START) },
        bottom = {
            PrimaryButton(
                stringResource(R.string.connect_connect),
                connect,
                enabled = canConnect,
                busy = state.busy,
            )
        },
    ) {
        AddressField(address) { address = it }
        OutlinedSecureTextField(
            state = password,
            label = { Text(stringResource(R.string.connect_password)) },
            supportingText = { Text(stringResource(R.string.connect_password_where)) },
            keyboardOptions =
                KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done,
                ),
            onKeyboardAction = { if (canConnect) connect() },
            modifier = Modifier.fillMaxWidth(),
        )
        ClearClipboardOffer(password.text.toString())
        if (typedHttp) ErrorLine(stringResource(R.string.common_not_encrypted_home))
        StateError(state)
        if (state.offerHttp) HttpChoice { model.useHttp(address, null, password.text.toString()) }
    }
}

@Composable
private fun ConfirmScreen(
    state: ConnectState,
    model: ConnectViewModel,
) = ConfirmContent(
    state,
    onBack = { model.go(Step.START) },
    onName = model::setName,
    onConnect = model::claim,
    onHttp = { model.useHttp(state.server ?: "", null, null) },
)

/** The server as the app will reach it, and the phone's name, before the code is sent. */
@Composable
fun ConfirmContent(
    state: ConnectState,
    onBack: () -> Unit,
    onName: (String) -> Unit,
    onConnect: () -> Unit,
    onHttp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val server = state.server?.toHttpUrl()
    Page(
        stringResource(R.string.connect_confirm_title),
        modifier = modifier,
        onBack = onBack,
        bottom = {
            PrimaryButton(
                stringResource(R.string.connect_connect),
                onConnect,
                enabled = state.name.isNotBlank(),
                busy = state.busy,
            )
        },
    ) {
        if (server != null) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SectionLabel(stringResource(R.string.settings_server))
                // The host as the app will reach it: an international look-alike shows as xn--.
                Text(
                    server.host + if (server.port != if (server.isHttps) 443 else 80) ":${server.port}" else "",
                    style = MaterialTheme.typography.titleMedium,
                )
                Muted(stringResource(R.string.connect_confirm_check))
            }
            if (!server.isHttps) ErrorLine(stringResource(R.string.common_not_encrypted_home))
        }
        OutlinedTextField(
            value = state.name,
            onValueChange = onName,
            label = { Text(stringResource(R.string.connect_name)) },
            supportingText = { Text(stringResource(R.string.connect_name_where)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        StateError(state)
        if (state.offerHttp) HttpChoice(onHttp)
    }
}

@Composable
private fun WaitingScreen(
    state: ConnectState,
    model: ConnectViewModel,
) = WaitingContent(state) { model.go(Step.START) }

/** The check digits, while the web app is asked to allow this phone. Leaving asks first: the request ends. */
@Composable
fun WaitingContent(
    state: ConnectState,
    modifier: Modifier = Modifier,
    onCancel: () -> Unit,
) {
    var confirm by rememberSaveable { mutableStateOf(false) }
    BackHandler { confirm = true }
    Page(stringResource(R.string.connect_waiting_title), modifier = modifier, bottom = {
        SecondaryButton(stringResource(R.string.common_cancel), onClick = { confirm = true })
    }) {
        Muted(stringResource(R.string.connect_waiting_allow))
        Text(
            state.check ?: "",
            style =
                MaterialTheme.typography.displayMedium.copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 12.sp,
                    fontFeatureSettings = "tnum",
                ),
            textAlign = TextAlign.Center,
            modifier =
                Modifier.fillMaxWidth().semantics {
                    contentDescription = (state.check ?: "").toList().joinToString(" ")
                },
        )
        Muted(stringResource(R.string.connect_waiting_match))
        if (state.tooMany) {
            ErrorLine(
                stringResource(R.string.connect_too_many),
                details = stringResource(R.string.connect_too_many_details),
            )
        }
        StateError(state)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Muted(stringResource(R.string.connect_waiting))
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.connect_stop_title)) },
            text = { Text(stringResource(R.string.connect_stop_text)) },
            confirmButton = {
                DialogButton(stringResource(R.string.connect_stop)) {
                    confirm = false
                    onCancel()
                }
            },
            dismissButton = { DialogButton(stringResource(R.string.connect_keep_waiting)) { confirm = false } },
        )
    }
}

@Composable
private fun HttpChoice(onUse: () -> Unit) {
    ErrorLine(stringResource(R.string.common_not_encrypted_home))
    SecondaryButton(stringResource(R.string.connect_use_http), onUse)
}

@Composable
private fun AddressField(
    value: String,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(stringResource(R.string.connect_address)) },
        placeholder = { Text(stringResource(R.string.connect_address_example)) },
        singleLine = true,
        keyboardOptions =
            KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Keeps the screen out of screenshots and the recent apps view while a password may be on it. */
@Composable
private fun SecureWindow() {
    val activity = LocalActivity.current ?: return
    DisposableEffect(activity) {
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}

/** Asks for the photos and videos, their location, and notifications; then the first backup starts. */
@Composable
private fun PermissionsScreen(
    state: ConnectState,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    var denied by rememberSaveable { mutableStateOf(false) }
    var blocked by rememberSaveable { mutableStateOf(false) }
    val activity = LocalActivity.current
    val media = MediaScanner.permissions
    val wanted =
        media +
            listOfNotNull(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Manifest.permission.ACCESS_MEDIA_LOCATION else null,
                if (Build.VERSION.SDK_INT >=
                    Build.VERSION_CODES.TIRAMISU
                ) {
                    Manifest.permission.POST_NOTIFICATIONS
                } else {
                    null
                },
            )
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            // "Selected photos only" leaves READ_MEDIA_IMAGES denied: the backup needs them all.
            val granted = media.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
            if (granted) {
                onDone()
            } else {
                denied = true
                // Asked and refused twice, Android stops asking: only its settings can give access then.
                blocked = activity != null &&
                    media.none { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
            }
        }
    // At once if already allowed, and on coming back from the phone's settings.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (media.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) onDone()
    }
    PermissionsContent(state, denied, blocked, onAllow = { launcher.launch(wanted.toTypedArray()) }) {
        openAppSettings(context)
    }
}

/** Connected: where, until when, and the one thing left, access to the photos. */
@Composable
fun PermissionsContent(
    state: ConnectState,
    denied: Boolean,
    /** Android no longer asks: only its settings can give access. */
    blocked: Boolean,
    onAllow: () -> Unit,
    modifier: Modifier = Modifier,
    onSettings: () -> Unit,
) {
    Page(
        stringResource(R.string.connect_connected),
        modifier = modifier,
        bottom = {
            when {
                blocked -> PrimaryButton(stringResource(R.string.hint_phone_settings), onSettings)
                denied -> PrimaryButton(stringResource(R.string.common_try_again), onAllow)
                else -> PrimaryButton(stringResource(R.string.connect_continue), onAllow)
            }
        },
    ) {
        StatusCard(
            Glyphs.Check,
            Tone.GOOD,
            state.server?.toHttpUrl()?.host ?: stringResource(R.string.connect_your_server),
            state.expiresAt?.let { stringResource(R.string.connect_until, Words.day(it * 1000)) },
        )
        if (denied) {
            ErrorLine(
                stringResource(R.string.connect_needs_photos),
                details = stringResource(R.string.connect_needs_photos_details),
            )
        } else {
            Text(stringResource(R.string.connect_next_photos))
        }
        Muted(stringResource(R.string.connect_sent_as_they_are))
    }
}

/**
 * After a paste, offers to clear the clipboard, where the password would otherwise stay for any app to read. A paste
 * shows as the field filling with the whole password at once.
 */
@Composable
private fun ClearClipboardOffer(text: String) {
    val context = LocalContext.current
    var offered by rememberSaveable { mutableStateOf(false) }
    var cleared by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(text) {
        if (!offered && !cleared && DevicePassword.isWellFormed(text.trim())) {
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            offered = clipboard.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString()
                ?.trim() == text.trim()
        }
    }
    if (offered && !cleared) {
        SecondaryButton(stringResource(R.string.connect_clear_clipboard), onClick = {
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                clipboard.clearPrimaryClip()
            } else {
                clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
            }
            cleared = true
        })
    }
}

/** The error of the last step, with its (i). */
@Composable
private fun StateError(state: ConnectState) =
    ErrorLine(state.error?.let { stringResource(it) }, details = state.errorDetails?.let { stringResource(it) })
