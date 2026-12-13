package app.aaps.plugins.sibionics.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.ComposablePluginContent
import app.aaps.core.ui.compose.ToolbarConfig
import app.aaps.core.ui.compose.clearFocusOnTap
import app.aaps.plugins.sibionics.R
import app.aaps.plugins.sibionics.SibionicsFoundDevice
import app.aaps.plugins.sibionics.SibionicsPlugin
import app.aaps.plugins.sibionics.SibionicsSession
import java.util.Locale
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.RadioButton
import androidx.compose.ui.text.input.KeyboardType
import tk.glucodata.drivers.sibionics.SibionicsAlgorithmSelection
import tk.glucodata.drivers.sibionics.SibionicsCustomAlgorithmModel
import java.text.NumberFormat
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Switch
import androidx.compose.ui.Alignment

/** Screen of the native Sibionics source: sensor code, transmitter search, link state, last value. */
class SibionicsComposeContent(private val plugin: SibionicsPlugin) : ComposablePluginContent {

    @Composable
    override fun Render(setToolbarConfig: (ToolbarConfig) -> Unit, onNavigateBack: () -> Unit, onSettings: (() -> Unit)?) {
        val title = stringResource(R.string.sibionics_native)
        LaunchedEffect(Unit) {
            setToolbarConfig(
                ToolbarConfig(
                    title = title,
                    navigationIcon = { IconButton(onClick = onNavigateBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null) } },
                    actions = {}
                )
            )
        }
        SibionicsScreen(plugin)
    }
}

@Composable
private fun SibionicsScreen(plugin: SibionicsPlugin) {
    val status by plugin.status.collectAsStateWithLifecycle()
    val found by plugin.found.collectAsStateWithLifecycle()
    val scanning by plugin.scanning.collectAsStateWithLifecycle()
    SibionicsScreenContent(
        status = status, found = found, scanning = scanning, initialCode = plugin.sensorCode(),
        hasPermission = plugin.hasBluetoothPermission(),
        formatGlucose = plugin::formatGlucose, formatTime = plugin::formatTime,
        onSetCode = plugin::setSensorCode, onScan = { all -> plugin.scan(all) }, onChoose = plugin::choose, onForget = plugin::forget,
        onAlgorithm = plugin::setAlgorithm, onSensitivity = plugin::setSensitivity
    )
}

/** The screen itself, from the status only, so it can also be drawn in a test. */
@Composable
internal fun SibionicsScreenContent(
    status: SibionicsPlugin.Status,
    found: List<SibionicsFoundDevice>,
    scanning: Boolean,
    initialCode: String,
    hasPermission: Boolean,
    formatGlucose: (Double?) -> String,
    formatTime: (Long) -> String,
    onSetCode: (String) -> Boolean,
    onScan: (Boolean) -> Unit,
    onChoose: (SibionicsFoundDevice) -> Unit,
    onForget: () -> Unit,
    onAlgorithm: (SibionicsAlgorithmSelection) -> Unit = {},
    onSensitivity: (Float?) -> Boolean = { true }
) {
    var code by remember { mutableStateOf(initialCode) }
    var codeError by remember { mutableStateOf(false) }
    var showCamera by remember { mutableStateOf(false) }
    var confirmForget by remember { mutableStateOf(false) }
    var showAll by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .clearFocusOnTap(focusManager)
            .verticalScroll(rememberScrollState())
            .padding(AapsSpacing.large),
        verticalArrangement = Arrangement.spacedBy(AapsSpacing.medium)
    ) {
        if (!hasPermission) Text(stringResource(R.string.sibionics_no_permission), color = MaterialTheme.colorScheme.error)

        if (status.sensorName.isEmpty()) {
            // Our addition (user 13.12): the sensor can be found by Bluetooth alone; the code on the box is optional
            // (it gives the exact factory sensitivity).
            SearchSection(found, scanning, showAll, { showAll = it }, onScan, onChoose, R.string.sibionics_step_search_first)
            Text(stringResource(R.string.sibionics_step_code_optional), style = MaterialTheme.typography.titleMedium)
            Button(onClick = { showCamera = !showCamera }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.sibionics_scan_code)) }
            if (showCamera) QrScanner(
                onScanned = { text ->
                    if (onSetCode(text)) {
                        code = text
                        showCamera = false
                        codeError = false
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(280.dp)
            )
            OutlinedTextField(
                value = code,
                onValueChange = { code = it; codeError = false },
                label = { Text(stringResource(R.string.sibionics_serial)) },
                isError = codeError,
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (codeError) Text(stringResource(R.string.sibionics_code_not_valid), color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = { codeError = !onSetCode(code.trim()) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.sibionics_save_code))
            }
            return@Column
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
                Text(stringResource(R.string.sibionics_sensor, status.sensorName), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.sibionics_sensitivity, String.format(Locale.getDefault(), "%.2f", status.sensitivity)))
                if (!status.sensitivityFromCode) Text(stringResource(R.string.sibionics_sensitivity_default), color = MaterialTheme.colorScheme.error)
                if (status.bleName.isNotEmpty()) Text(stringResource(R.string.sibionics_transmitter, status.bleName))
            }
        }

        AlgorithmCard(status, onAlgorithm, onSensitivity)

        if (status.bleName.isEmpty()) {
            SearchSection(found, scanning, showAll, { showAll = it }, onScan, onChoose, R.string.sibionics_step_search)
        } else {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
                    Text(stringResource(phaseText(status.phase, status.connected)))
                    if (status.authFailed) Text(stringResource(R.string.sibionics_auth_failed), color = MaterialTheme.colorScheme.error)
                    Text(stringResource(R.string.sibionics_last_value, formatGlucose(status.lastGlucoseMgdl), formatTime(status.lastSeen)))
                    Text(stringResource(R.string.sibionics_session_start, formatTime(status.sessionStart)))
                }
            }
        }

        TextButton(onClick = { confirmForget = true }) { Text(stringResource(R.string.sibionics_forget)) }
    }

    if (confirmForget) AlertDialog(
        onDismissRequest = { confirmForget = false },
        text = { Text(stringResource(R.string.sibionics_forget_confirm)) },
        confirmButton = {
            TextButton(onClick = {
                confirmForget = false
                code = ""
                onForget()
            }) { Text(stringResource(R.string.sibionics_forget)) }
        },
        dismissButton = { TextButton(onClick = { confirmForget = false }) { Text(stringResource(R.string.sibionics_cancel)) } }
    )
}

private fun phaseText(phase: SibionicsSession.Phase, connected: Boolean): Int = when {
    phase == SibionicsSession.Phase.STREAMING -> R.string.sibionics_state_streaming
    phase != SibionicsSession.Phase.IDLE      -> R.string.sibionics_state_handshake
    connected                                 -> R.string.sibionics_state_connected
    else                                      -> R.string.sibionics_state_searching
}

/** The JugglucoNG models in the order JugglucoNG shows them. */
private val models = listOf(
    SibionicsCustomAlgorithmModel.STOCK to (R.string.sibionics_algo_stock to R.string.sibionics_algo_stock_desc),
    SibionicsCustomAlgorithmModel.RESPONSIVE_ESTIMATOR to (R.string.sibionics_algo_responsive to R.string.sibionics_algo_responsive_desc),
    SibionicsCustomAlgorithmModel.BALANCED_TRACKER to (R.string.sibionics_algo_balanced to R.string.sibionics_algo_balanced_desc),
    SibionicsCustomAlgorithmModel.STATE_MODEL to (R.string.sibionics_algo_state to R.string.sibionics_algo_state_desc),
    SibionicsCustomAlgorithmModel.ADAPTIVE_V2 to (R.string.sibionics_algo_v2 to R.string.sibionics_algo_v2_desc)
)

/** Sensor algorithm: the glucose model, calibrations inside it and the sensitivity, as in JugglucoNG. */
@Composable
private fun AlgorithmCard(
    status: SibionicsPlugin.Status,
    onAlgorithm: (SibionicsAlgorithmSelection) -> Unit,
    onSensitivity: (Float?) -> Boolean
) {
    var sensitivityText by remember(status.sensitivityUsed) { mutableStateOf(String.format(Locale.getDefault(), "%.2f", status.sensitivityUsed)) }
    var sensitivityError by remember { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
            Text(stringResource(R.string.sibionics_algo_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.sibionics_algo_warning), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            models.forEach { (model, texts) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(selected = status.algorithm.model == model, onClick = { onAlgorithm(status.algorithm.withModel(model)) }),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = status.algorithm.model == model, onClick = null)
                    Column(modifier = Modifier.padding(start = AapsSpacing.medium)) {
                        Text(stringResource(texts.first))
                        Text(stringResource(texts.second), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.sibionics_algo_calibration))
                    Text(stringResource(R.string.sibionics_algo_calibration_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = status.algorithm.calibrationEnabled, onCheckedChange = { onAlgorithm(status.algorithm.withCalibration(it)) })
            }
            OutlinedTextField(
                value = sensitivityText,
                onValueChange = { sensitivityText = it; sensitivityError = false },
                label = { Text(stringResource(R.string.sibionics_algo_sensitivity)) },
                supportingText = { Text(stringResource(R.string.sibionics_algo_sensor_value, String.format(Locale.getDefault(), "%.2f", status.sensitivity))) },
                isError = sensitivityError,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth()
            )
            if (sensitivityError) Text(stringResource(R.string.sibionics_algo_sensitivity_bad), color = MaterialTheme.colorScheme.error)
            Row(horizontalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
                OutlinedButton(onClick = {
                    val value = NumberFormat.getInstance(Locale.getDefault()).runCatching { parse(sensitivityText.trim())?.toFloat() }.getOrNull()
                    sensitivityError = value == null || !onSensitivity(value)
                }) { Text(stringResource(R.string.sibionics_algo_sensitivity_save)) }
                if (status.sensitivityByHand) TextButton(onClick = {
                    sensitivityError = false
                    onSensitivity(null)
                }) { Text(stringResource(R.string.sibionics_algo_sensitivity_sensor)) }
            }
        }
    }
}

/** The Bluetooth search: the switch to list every device, the button, and what was found. */
@Composable
private fun SearchSection(
    found: List<SibionicsFoundDevice>,
    scanning: Boolean,
    showAll: Boolean,
    onShowAll: (Boolean) -> Unit,
    onScan: (Boolean) -> Unit,
    onChoose: (SibionicsFoundDevice) -> Unit,
    @StringRes title: Int
) {
    Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.sibionics_show_all), modifier = Modifier.weight(1f))
        Switch(checked = showAll, onCheckedChange = onShowAll, enabled = !scanning)
    }
    Button(onClick = { onScan(showAll) }, enabled = !scanning, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(if (scanning) R.string.sibionics_searching else R.string.sibionics_search))
    }
    if (!scanning && showAll && found.none { it.sibionics }) Text(stringResource(R.string.sibionics_not_seen_hint), style = MaterialTheme.typography.bodySmall)
    found.filter { it.sibionics }.forEach { device ->
        Card(modifier = Modifier
            .fillMaxWidth()
            .clickable { onChoose(device) }) {
            Text(stringResource(R.string.sibionics_found_device, device.name, device.rssi), modifier = Modifier.padding(AapsSpacing.large))
        }
    }
    found.filter { !it.sibionics }.forEach { device ->
        Text(
            stringResource(R.string.sibionics_other_device, device.name.ifEmpty { stringResource(R.string.sibionics_no_name) }, device.address, device.rssi),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
