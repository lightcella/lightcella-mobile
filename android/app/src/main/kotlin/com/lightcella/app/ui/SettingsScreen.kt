package com.lightcella.app.ui

import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.lightcella.app.Connection
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Composable
fun SettingsScreen(
    model: HomeViewModel,
    onBack: () -> Unit,
    onDisconnected: () -> Unit,
) {
    val state by model.state.collectAsState()
    val context = LocalContext.current
    SettingsContent(
        state,
        onBack,
        onPaused = { if (it) model.pause() else model.resume() },
        onMobileData = model::setUseMobileData,
        onCharging = model::setOnlyWhileCharging,
        onDisconnect = { model.disconnect(onDisconnected) },
        onWebApp = { state.connection?.let { openWebApp(context, it.server) } },
        version = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "",
    )
}

@Composable
fun SettingsContent(
    state: HomeState,
    onBack: () -> Unit,
    onPaused: (Boolean) -> Unit,
    onMobileData: (Boolean) -> Unit,
    onCharging: (Boolean) -> Unit,
    onDisconnect: () -> Unit,
    version: String,
    onWebApp: () -> Unit = {},
) {
    var confirm by rememberSaveable { mutableStateOf(false) }
    var licences by rememberSaveable { mutableStateOf(false) }
    Page("Settings", onBack = onBack) {
        Rows(
            { SwitchRow("Pause backups", "Stops all uploads", state.paused, onPaused) },
            { SwitchRow("Use mobile data", "Otherwise only on Wi-Fi", state.useMobileData, onMobileData) },
            {
                SwitchRow(
                    "Only while charging",
                    "Saves battery",
                    state.onlyWhileCharging,
                    onCharging,
                )
            },
        )
        state.connection?.let { ServerCard(it, onWebApp) }
        Column {
            LinkButton("Disconnect this phone", color = MaterialTheme.colorScheme.error) { confirm = true }
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Muted("Lightcella $version")
                DialogButton("Licences", color = MaterialTheme.colorScheme.onSurfaceVariant) { licences = true }
            }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Disconnect this phone?") },
            text = {
                Text(
                    "Backups stop and this phone forgets its folder choices. Nothing is deleted on the server. " +
                        "Delete this phone's device password in the web app too.",
                )
            },
            confirmButton = {
                DialogButton("Disconnect", color = MaterialTheme.colorScheme.error) {
                    confirm = false
                    onDisconnect()
                }
            },
            dismissButton = { DialogButton("Cancel") { confirm = false } },
        )
    }
    if (licences) {
        AlertDialog(
            onDismissRequest = { licences = false },
            title = { Text("Licences") },
            text = {
                Text(
                    "Inter, by Rasmus Andersson: SIL Open Font License 1.1.\n\n" +
                        "AndroidX, CameraX, Jetpack Compose, OkHttp, Kotlin and ZXing: Apache License 2.0.",
                )
            },
            confirmButton = { DialogButton("OK") { licences = false } },
        )
    }
}

/** The server, as the app reaches it, and this phone's name and expiry there. */
@Composable
private fun ServerCard(
    connection: Connection,
    onWebApp: () -> Unit,
) {
    val url = connection.server.toHttpUrlOrNull()
    val address =
        when {
            url == null -> connection.server
            url.isHttps && url.port == 443 -> url.host
            else -> url.toString().removeSuffix("/")
        }
    val expiry = connection.expiresAt?.let { "connected until " + Words.day(it * 1000) } ?: "connected, no end date"
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionLabel("Server")
        Column(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(address, style = MaterialTheme.typography.titleMedium)
            Muted(listOf(connection.name, expiry).filter { it.isNotEmpty() }.joinToString(" · "))
            if (url != null && !url.isHttps) {
                Text(
                    "Not encrypted",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        SecondaryButton("Open web app", onWebApp)
    }
}
