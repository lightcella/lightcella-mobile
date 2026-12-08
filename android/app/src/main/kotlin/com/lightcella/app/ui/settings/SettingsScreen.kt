package com.lightcella.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lightcella.app.AppState
import com.lightcella.app.R
import com.lightcella.app.data.Connection
import com.lightcella.app.ui.common.ChoiceRow
import com.lightcella.app.ui.common.DAY
import com.lightcella.app.ui.common.DialogButton
import com.lightcella.app.ui.common.HOUR
import com.lightcella.app.ui.common.LinkButton
import com.lightcella.app.ui.common.MINUTE
import com.lightcella.app.ui.common.Muted
import com.lightcella.app.ui.common.Page
import com.lightcella.app.ui.common.Rows
import com.lightcella.app.ui.common.SecondaryButton
import com.lightcella.app.ui.common.SectionLabel
import com.lightcella.app.ui.common.SwitchRow
import com.lightcella.app.ui.common.Words
import com.lightcella.app.ui.common.appVersion
import com.lightcella.app.ui.common.openWebApp
import com.lightcella.app.ui.common.waitText
import com.lightcella.core.Battery
import com.lightcella.core.ServerAddress
import com.lightcella.core.Waiting
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlin.math.roundToInt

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
        onWait = model::setWait,
        onMobileData = model::setUseMobileData,
        onCharging = model::setOnlyWhileCharging,
        onMinBattery = model::setMinBattery,
        onVideos = model::setVideos,
        onBackUpMissing = model::backUpWhatIsMissing,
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
    onWait: (Long) -> Unit,
    onMobileData: (Boolean) -> Unit,
    onCharging: (Boolean) -> Unit,
    onMinBattery: (Int) -> Unit,
    onVideos: (Boolean) -> Unit,
    onBackUpMissing: () -> Unit,
    onDisconnect: () -> Unit,
    version: String,
    modifier: Modifier = Modifier,
    onWebApp: () -> Unit = {},
) {
    var confirm by rememberSaveable { mutableStateOf(false) }
    var comparing by rememberSaveable { mutableStateOf(false) }
    var licences by rememberSaveable { mutableStateOf(false) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var choosingBattery by rememberSaveable { mutableStateOf(false) }
    Page(stringResource(R.string.common_settings), modifier = modifier, onBack = onBack) {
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
                ChoiceRow(
                    stringResource(R.string.settings_wait),
                    stringResource(R.string.settings_wait_line),
                    if (state.waitSeconds <= Waiting.MIN_SECONDS) {
                        stringResource(R.string.settings_wait_off, waitText(Waiting.MIN_SECONDS))
                    } else {
                        waitText(state.waitSeconds)
                    },
                    stringResource(R.string.settings_wait_details),
                ) { choosing = true }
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
            {
                ChoiceRow(
                    stringResource(R.string.settings_battery),
                    stringResource(R.string.settings_battery_line),
                    if (state.minBattery == 0) {
                        stringResource(R.string.settings_battery_off)
                    } else {
                        stringResource(R.string.settings_battery_value, state.minBattery)
                    },
                    pluralStringResource(R.plurals.settings_battery_details, Battery.MARGIN, Battery.MARGIN),
                ) { choosingBattery = true }
            },
            {
                SwitchRow(
                    stringResource(R.string.settings_videos),
                    stringResource(R.string.settings_videos_line),
                    state.videos,
                    onVideos,
                )
            },
        )
        state.connection?.let { ServerCard(it, onWebApp) }
        Rows(
            {
                ChoiceRow(
                    stringResource(R.string.settings_missing),
                    stringResource(R.string.settings_missing_line),
                    "",
                    null,
                ) { comparing = true }
            },
        )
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
    if (comparing) {
        AlertDialog(
            onDismissRequest = { comparing = false },
            title = { Text(stringResource(R.string.settings_missing_title)) },
            text = { Text(stringResource(R.string.settings_missing_text)) },
            confirmButton = {
                DialogButton(stringResource(R.string.settings_missing_confirm)) {
                    comparing = false
                    onBackUpMissing()
                }
            },
            dismissButton = { DialogButton(stringResource(R.string.common_cancel)) { comparing = false } },
        )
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
    if (choosing) {
        WaitDialog(state.waitSeconds, onChosen = onWait, onDismiss = { choosing = false })
    }
    if (choosingBattery) {
        BatteryDialog(state.minBattery, onChosen = onMinBattery, onDismiss = { choosingBattery = false })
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

/** A slider from the lowest level Android already holds runs back at (the end that means none) to [Battery.HIGHEST]. */
@Composable
private fun BatteryDialog(
    current: Int,
    onChosen: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val slider =
        rememberSliderState(
            value = if (current == 0) Battery.LOWEST.toFloat() else current.toFloat(),
            steps = (Battery.HIGHEST - Battery.LOWEST) / 5 - 1,
            trackRange = Battery.LOWEST.toFloat()..Battery.HIGHEST.toFloat(),
        )
    val percent = slider.value.roundToInt()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_battery)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (percent <= Battery.LOWEST) {
                        stringResource(R.string.settings_battery_off)
                    } else {
                        stringResource(R.string.settings_battery_value, percent)
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
                Slider(state = slider, onValueChange = { slider.value = it })
                Muted(stringResource(R.string.settings_battery_dialog_text))
            }
        },
        confirmButton = {
            DialogButton(stringResource(R.string.settings_wait_save)) {
                onChosen(if (percent <= Battery.LOWEST) 0 else percent)
                onDismiss()
            }
        },
        dismissButton = { DialogButton(stringResource(R.string.common_cancel), onClick = onDismiss) },
    )
}

private val PRESETS = listOf(0L, MINUTE, 5 * MINUTE, 15 * MINUTE, HOUR)

/** The presets, and a field for any other duration. */
@Composable
private fun WaitDialog(
    current: Long,
    onChosen: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    // What is stored is never below the minimum, so Off is the minimum.
    val shown = if (current == Waiting.MIN_SECONDS) 0L else current
    val startsCustom = shown !in PRESETS
    var custom by rememberSaveable { mutableStateOf(startsCustom) }
    if (custom) {
        CustomWait(
            current,
            onChosen = {
                onChosen(it)
                onDismiss()
            },
            // Opened straight into it, there is no list to go back to.
            onCancel = if (startsCustom) onDismiss else ({ custom = false }),
            onDismiss = onDismiss,
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_wait)) },
        text = {
            Column {
                for (seconds in PRESETS) {
                    val label =
                        if (seconds == 0L) {
                            stringResource(R.string.settings_wait_off, waitText(Waiting.MIN_SECONDS))
                        } else {
                            waitText(seconds)
                        }
                    ChoiceOption(label, selected = shown == seconds) {
                        onChosen(seconds)
                        onDismiss()
                    }
                }
                ChoiceOption(stringResource(R.string.settings_wait_custom), selected = false) { custom = true }
            }
        },
        confirmButton = {},
        dismissButton = { DialogButton(stringResource(R.string.common_cancel), onClick = onDismiss) },
    )
}

@Composable
private fun ChoiceOption(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(selected, role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(text)
    }
}

private val UNITS = listOf(MINUTE, HOUR, DAY)

/** An amount and the unit of it: minutes, hours or days. */
@Composable
private fun CustomWait(
    current: Long,
    onChosen: (Long) -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
) {
    val startUnit = UNITS.lastOrNull { current % it == 0L && current >= it } ?: MINUTE
    var unit by rememberSaveable { mutableLongStateOf(startUnit) }
    var amount by rememberSaveable { mutableStateOf((current / startUnit).coerceAtLeast(1).toString()) }
    val seconds = amount.toLongOrNull()?.takeIf { it in 1..MAX_AMOUNT }?.times(unit)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_wait_custom_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = amount,
                    onValueChange = { amount = it.filter(Char::isDigit).take(3) },
                    label = { Text(stringResource(R.string.settings_wait_amount)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (u in UNITS) {
                        FilterChip(
                            selected = unit == u,
                            onClick = { unit = u },
                            label = { Text(waitUnitName(u)) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            DialogButton(
                stringResource(R.string.settings_wait_save),
                color =
                    if (seconds != null) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
            ) { seconds?.let(onChosen) }
        },
        dismissButton = { DialogButton(stringResource(R.string.common_cancel), onClick = onCancel) },
    )
}

@Composable
private fun waitUnitName(unit: Long): String =
    stringResource(
        when (unit) {
            DAY -> R.string.settings_wait_days
            HOUR -> R.string.settings_wait_hours
            else -> R.string.settings_wait_minutes
        },
    )

private const val MAX_AMOUNT = 999L
