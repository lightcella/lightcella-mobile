package com.lightcella.app.ui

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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.lightcella.core.DevicePassword
import okhttp3.HttpUrl.Companion.toHttpUrl

/** The connect flow, one screen per [Step]. [onDone] once the phone is connected and the permissions asked. */
@Composable
fun ConnectFlow(
    model: ConnectViewModel,
    onDone: () -> Unit,
) {
    val state by model.state.collectAsState()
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
            PermissionsScreen(onDone)
        }
    }
}

@Composable
private fun StartScreen(
    state: ConnectState,
    model: ConnectViewModel,
) {
    Page("Connect to Lightcella") {
        Muted("In the web app, open Settings, then Device passwords, and choose Add a phone.")
        ErrorLine(state.error)
        PrimaryButton("Scan QR code", { model.go(Step.SCAN) })
        SecondaryButton("Enter a code", { model.go(Step.CODE) })
        SecondaryButton("Use a device password", { model.go(Step.PASSWORD) })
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
    Page("Enter a code", onBack = { model.go(Step.START) }) {
        AddressField(address) { address = it }
        OutlinedTextField(
            value = code,
            onValueChange = { code = it.take(14) },
            label = { Text("Code") },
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
        ErrorLine(state.error)
        PrimaryButton("Continue", { model.enterCode(address, code) }, enabled = canContinue)
    }
}

@Composable
private fun PasswordScreen(
    state: ConnectState,
    model: ConnectViewModel,
) {
    var address by rememberSaveable { mutableStateOf(state.typedAddress) }
    // Not saved across process death: a password is not written to the saved state.
    val password = androidx.compose.runtime.remember { TextFieldState() }
    SecureWindow()
    Page("Use a device password", onBack = { model.go(Step.START) }) {
        Muted("Make one in the web app, under Settings, then Device passwords.")
        AddressField(address) { address = it }
        OutlinedSecureTextField(
            state = password,
            label = { Text("Device password") },
            keyboardOptions =
                KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done,
                ),
            onKeyboardAction = {
                if (address.isNotBlank() && password.text.isNotBlank() && !state.busy) {
                    model.usePassword(address, password.text.toString())
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        ClearClipboardOffer(password.text.toString())
        ErrorLine(state.error)
        if (state.offerHttp) HttpChoice { model.useHttp(address, null, password.text.toString()) }
        PrimaryButton(
            "Connect",
            { model.usePassword(address, password.text.toString()) },
            enabled = address.isNotBlank() && password.text.isNotBlank(),
            busy = state.busy,
        )
    }
}

@Composable
private fun ConfirmScreen(
    state: ConnectState,
    model: ConnectViewModel,
) {
    val server = state.server?.toHttpUrl()
    Page("Connect this phone?", onBack = { model.go(Step.START) }) {
        if (server != null) {
            Muted("Server")
            // The host as the app will reach it: an international look-alike shows as xn--.
            Text(
                server.host + if (server.port != if (server.isHttps) 443 else 80) ":${server.port}" else "",
                style = MaterialTheme.typography.titleMedium,
            )
            if (!server.isHttps) {
                ErrorLine("Not encrypted (http). Use it only on your home network.")
            }
        }
        OutlinedTextField(
            value = state.name,
            onValueChange = model::setName,
            label = { Text("Name of this phone") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        ErrorLine(state.error)
        if (state.offerHttp) HttpChoice { model.useHttp(state.server ?: "", null, null) }
        PrimaryButton("Connect", model::claim, enabled = state.name.isNotBlank(), busy = state.busy)
    }
}

@Composable
private fun WaitingScreen(
    state: ConnectState,
    model: ConnectViewModel,
) {
    Page("Allow this phone", onBack = { model.go(Step.START) }) {
        Muted("In the web app, allow the phone showing these digits.")
        Centered {
            Text(
                state.check ?: "",
                style =
                    MaterialTheme.typography.displaySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        letterSpacing = 8.sp,
                    ),
                textAlign = TextAlign.Center,
            )
        }
        if (state.tooMany) {
            ErrorLine(
                "Your account has 20 device passwords. Delete one in the web app.",
            )
        }
        ErrorLine(state.error)
        Muted("Decline the request on the web if the digits differ.")
    }
}

@Composable
private fun HttpChoice(onUse: () -> Unit) {
    ErrorLine("Not encrypted (http). Use it only on your home network.")
    SecondaryButton("Use http instead", onUse)
}

@Composable
private fun AddressField(
    value: String,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text("Server address") },
        placeholder = { Text("photos.example.com") },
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
private fun PermissionsScreen(onDone: () -> Unit) {
    val context = LocalContext.current
    var denied by rememberSaveable { mutableStateOf(false) }
    val media =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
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
            if (granted) onDone() else denied = true
        }
    // At once if already allowed, and on coming back from the phone's settings.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (media.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) onDone()
    }
    Page("Allow access to your photos") {
        Muted("Lightcella sends your photos and videos as they are, with their location.")
        if (denied) {
            ErrorLine(
                "Lightcella needs access to all photos and videos.",
                details =
                    "Choosing selected photos only, or denying, stops the backup. " +
                        "Allow all photos in Android's settings for Lightcella, under Permissions.",
            )
        }
        PrimaryButton("Allow", { launcher.launch(wanted.toTypedArray()) })
        if (denied) SecondaryButton("Open settings") { openAppSettings(context) }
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
        SecondaryButton("Clear the copied password") {
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                clipboard.clearPrimaryClip()
            } else {
                clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
            }
            cleared = true
        }
    }
}
