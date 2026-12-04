package com.lightcella.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lightcella.app.AppState
import com.lightcella.app.R
import com.lightcella.app.data.Connection
import com.lightcella.app.ui.common.DialogButton
import com.lightcella.app.ui.common.LinkButton
import com.lightcella.app.ui.common.Muted
import com.lightcella.app.ui.common.Page
import com.lightcella.app.ui.common.Rows
import com.lightcella.app.ui.common.SecondaryButton
import com.lightcella.app.ui.common.SectionLabel
import com.lightcella.app.ui.common.SwitchRow
import com.lightcella.app.ui.common.Words
import com.lightcella.app.ui.common.appVersion
import com.lightcella.app.ui.common.openWebApp
import com.lightcella.core.ServerAddress
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Composable
fun SettingsScreen(
    model: SettingsViewModel,
    onBack: () -> Unit,
    onDisconnected: () -> Unit,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    SettingsContent(
        state,
        onBack,
        onPaused = model::setPaused,
        onMobileData = model::setUseMobileData,
        onCharging = model::setOnlyWhileCharging,
        onDisconnect = { model.disconnect(onDisconnected) },
        onWebApp = { state.connection?.let { openWebApp(context, it.server) } },
        version = appVersion(context),
    )
}

@Composable
fun SettingsContent(
    state: AppState,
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
    Page(stringResource(R.string.common_settings), onBack = onBack) {
        Rows(
            {
                SwitchRow(
                    stringResource(R.string.settings_pause),
                    stringResource(R.string.settings_pause_line),
                    state.paused,
                    onPaused,
                )
            },
            {
                SwitchRow(
                    stringResource(R.string.settings_mobile_data),
                    stringResource(R.string.settings_mobile_data_line),
                    state.useMobileData,
                    onMobileData,
                )
            },
            {
                SwitchRow(
                    stringResource(R.string.settings_charging),
                    stringResource(R.string.settings_charging_line),
                    state.onlyWhileCharging,
                    onCharging,
                )
            },
        )
        state.connection?.let { ServerCard(it, onWebApp) }
        Column {
            LinkButton(stringResource(R.string.settings_disconnect), color = MaterialTheme.colorScheme.error) {
                confirm =
                    true
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Muted(
                    state.serverVersion?.let { stringResource(R.string.settings_versions, version, it) }
                        ?: stringResource(R.string.settings_version, version),
                )
                DialogButton(
                    stringResource(R.string.settings_licences),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                ) {
                    licences =
                        true
                }
            }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.settings_disconnect_title)) },
            text = {
                Text(stringResource(R.string.settings_disconnect_text))
            },
            confirmButton = {
                DialogButton(
                    stringResource(R.string.settings_disconnect_confirm),
                    color = MaterialTheme.colorScheme.error,
                ) {
                    confirm = false
                    onDisconnect()
                }
            },
            dismissButton = { DialogButton(stringResource(R.string.common_cancel)) { confirm = false } },
        )
    }
    if (licences) {
        AlertDialog(
            onDismissRequest = { licences = false },
            title = { Text(stringResource(R.string.settings_licences)) },
            text = {
                Text(stringResource(R.string.settings_licences_text))
            },
            confirmButton = { DialogButton(stringResource(R.string.common_ok)) { licences = false } },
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
    val address = url?.let(ServerAddress::shown) ?: connection.server
    val expiry =
        connection.expiresAt?.let { stringResource(R.string.settings_connected_until, Words.day(it * 1000)) }
            ?: stringResource(R.string.settings_connected_no_end)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionLabel(stringResource(R.string.settings_server))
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
                    stringResource(R.string.common_not_encrypted),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        SecondaryButton(stringResource(R.string.settings_open_web_app), onWebApp)
    }
}
