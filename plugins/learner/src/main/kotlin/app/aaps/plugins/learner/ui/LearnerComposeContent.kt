package app.aaps.plugins.learner.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.ComposablePluginContent
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.core.ui.compose.ToolbarConfig
import app.aaps.plugins.learner.BasalChange
import app.aaps.plugins.learner.LearnerPlugin.Status
import app.aaps.plugins.learner.HourSource
import app.aaps.plugins.learner.LearnerPlugin
import app.aaps.plugins.learner.R
import app.aaps.plugins.learner.aimi.AimiBasalStatus

/** The learner's screen: the basal proposal with "Внести" / "Отказаться", and what it measured per hour. */
class LearnerComposeContent(private val plugin: LearnerPlugin) : ComposablePluginContent {

    @Composable
    override fun Render(setToolbarConfig: (ToolbarConfig) -> Unit, onNavigateBack: () -> Unit, onSettings: (() -> Unit)?) {
        val title = stringResource(R.string.learner_name)
        LaunchedEffect(Unit) {
            setToolbarConfig(
                ToolbarConfig(
                    title = title,
                    navigationIcon = { IconButton(onClick = onNavigateBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null) } },
                    actions = {}
                )
            )
        }
        LearnerScreen(plugin)
    }
}

@Composable
private fun LearnerScreen(plugin: LearnerPlugin) {
    val status by plugin.status.collectAsStateWithLifecycle()
    val aimi by plugin.aimiBasal.status.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { plugin.aimiBasal.refresh() }
    LearnerScreenContent(
        status = status,
        aimi = aimi,
        onAimiSwitch = plugin.aimiBasal::setEnabled,
        onAimiMax = plugin::changeAimiBasalMax,
        onPeakDiaLive = plugin::setPeakDiaLive,
        onAccept = { plugin.accept() },
        onRefuse = plugin::refuse,
        onAcceptDura = plugin::acceptDura,
        onRefuseDura = plugin::refuseDura,
        onAcceptPct = plugin::acceptPct,
        onRefusePct = plugin::refusePct
    )
}

/** The screen itself, from the status only, so it can also be drawn in a test. */
@Composable
internal fun LearnerScreenContent(
    status: Status,
    onAccept: () -> Unit,
    onRefuse: () -> Unit,
    onAcceptDura: () -> Unit,
    onRefuseDura: () -> Unit,
    onAcceptPct: () -> Unit = {},
    onRefusePct: () -> Unit = {},
    aimi: AimiBasalStatus = AimiBasalStatus(),
    onAimiSwitch: (Boolean) -> Unit = {},
    onAimiMax: (Double) -> Unit = {},
    onPeakDiaLive: (Boolean) -> Unit = {}
) {
    val dateUtil = LocalDateUtil.current
    var confirm by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(AapsSpacing.large),
        verticalArrangement = Arrangement.spacedBy(AapsSpacing.medium)
    ) {
        Text(
            if (status.lastCardAt > 0) stringResource(R.string.learner_last_card, dateUtil.dateAndTimeString(status.lastCardAt))
            else stringResource(R.string.learner_no_card_yet),
            style = MaterialTheme.typography.bodyMedium
        )
        Text(stringResource(R.string.learner_next_card, dateUtil.dateAndTimeString(status.nextCardAt)), style = MaterialTheme.typography.bodyMedium)
        if (status.message.isNotEmpty()) Text(status.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)

        status.proposal?.let { p ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
                    Text(stringResource(R.string.learner_proposal_title, p.profileName), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.learner_proposal_why), style = MaterialTheme.typography.bodySmall)
                    p.changes.forEach { ChangeRow(it) }
                    Row(horizontalArrangement = Arrangement.spacedBy(AapsSpacing.medium)) {
                        Button(onClick = { confirm = true }, enabled = !status.busy) { Text(stringResource(R.string.learner_accept)) }
                        OutlinedButton(onClick = onRefuse, enabled = !status.busy) { Text(stringResource(R.string.learner_refuse)) }
                    }
                }
            }
            if (confirm) AlertDialog(
                onDismissRequest = { confirm = false },
                title = { Text(stringResource(R.string.learner_confirm_title, p.profileName)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
                        p.changes.forEach { ChangeRow(it) }
                        Text(stringResource(R.string.learner_confirm_text))
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        confirm = false
                        onAccept()
                    }) { Text(stringResource(R.string.learner_accept)) }
                },
                dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.learner_cancel)) } }
            )
        } ?: Text(stringResource(R.string.learner_no_proposal), style = MaterialTheme.typography.bodyMedium)

        PctSection(status, onAcceptPct, onRefusePct)
        DuraSection(status, onAcceptDura, onRefuseDura)
        PeakDiaSection(status, onPeakDiaLive)
        AimiBasalSection(aimi, onAimiSwitch, onAimiMax)

        if (status.hours.isNotEmpty()) {
            Text(stringResource(R.string.learner_hours_title), style = MaterialTheme.typography.titleMedium)
            status.hours.forEach { h ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.learner_hour, h.hour), modifier = Modifier.weight(1f))
                    Text(stringResource(R.string.learner_rate, h.profile), modifier = Modifier.weight(1f))
                    Text(h.need?.let { stringResource(R.string.learner_rate, it) } ?: "—", modifier = Modifier.weight(1f))
                    Text(
                        stringResource(
                            when (h.source) {
                                HourSource.MEASURED -> R.string.learner_measured
                                HourSource.ESTIMATE -> R.string.learner_estimate
                                HourSource.NONE     -> R.string.learner_no_data
                            }
                        ),
                        modifier = Modifier.weight(1.4f), style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }
}

@Composable
private fun ChangeRow(c: BasalChange) {
    Text(stringResource(R.string.learner_change, c.hour, c.from, c.to), fontWeight = FontWeight.SemiBold)
}

/** The dura card: what it saw, the rule, and a proposal with "Внести" / "Отказаться" when there is one. */
@Composable
private fun DuraSection(status: Status, onAccept: () -> Unit, onRefuse: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
            Text(stringResource(R.string.learner_dura_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.learner_dura_now, status.dura), style = MaterialTheme.typography.bodyMedium)
            status.lastDura?.let { Text(stringResource(R.string.learner_dura_seen, it.first, it.second), style = MaterialTheme.typography.bodyMedium) }
            Text(stringResource(R.string.learner_dura_rule), style = MaterialTheme.typography.bodySmall)
            status.duraProposal?.let { p ->
                Text(stringResource(R.string.learner_dura_change, p.from, p.to), fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(AapsSpacing.medium)) {
                    Button(onClick = { confirm = true }, enabled = !status.busy) { Text(stringResource(R.string.learner_accept)) }
                    OutlinedButton(onClick = onRefuse, enabled = !status.busy) { Text(stringResource(R.string.learner_refuse)) }
                }
                if (confirm) AlertDialog(
                    onDismissRequest = { confirm = false },
                    title = { Text(stringResource(R.string.learner_dura_title)) },
                    text = { Text(stringResource(R.string.learner_dura_change, p.from, p.to), fontWeight = FontWeight.SemiBold) },
                    confirmButton = {
                        TextButton(onClick = {
                            confirm = false
                            onAccept()
                        }) { Text(stringResource(R.string.learner_accept)) }
                    },
                    dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.learner_cancel)) } }
                )
            }
        }
    }
}

/** The live AIMI basal learner: the switch (turning it on asks first), its multipliers and the highest one. */
@Composable
private fun AimiBasalSection(aimi: AimiBasalStatus, onSwitch: (Boolean) -> Unit, onMax: (Double) -> Unit) {
    val dateUtil = LocalDateUtil.current
    var confirm by remember { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.learner_aimi_basal_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Switch(checked = aimi.enabled, onCheckedChange = { on -> if (on) confirm = true else onSwitch(false) })
            }
            Text(stringResource(R.string.learner_aimi_basal_used, aimi.used), fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.learner_aimi_basal_scales, aimi.shortTerm, aimi.mediumTerm, aimi.longTerm, aimi.combined), style = MaterialTheme.typography.bodyMedium)
            if (aimi.at > 0) Text(stringResource(R.string.learner_aimi_basal_at, dateUtil.dateAndTimeString(aimi.at)), style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(AapsSpacing.medium)) {
                Text(stringResource(R.string.learner_aimi_basal_max, aimi.max), modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { onMax(-0.1) }) { Text("−") }
                OutlinedButton(onClick = { onMax(0.1) }) { Text("+") }
            }
            Text(stringResource(R.string.learner_aimi_basal_rule), style = MaterialTheme.typography.bodySmall)
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.learner_aimi_basal_title)) },
        text = { Text(stringResource(R.string.learner_aimi_basal_confirm, aimi.max)) },
        confirmButton = {
            TextButton(onClick = {
                confirm = false
                onSwitch(true)
            }) { Text(stringResource(R.string.learner_aimi_basal_turn_on)) }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.learner_cancel)) } }
    )
}

/** The peak / DIA card (AIMI estimator): what it learned next to the profile. Report only, no buttons. */
@Composable
private fun PeakDiaSection(status: Status, onLive: (Boolean) -> Unit) {
    val dateUtil = LocalDateUtil.current
    var confirm by remember { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
            Text(stringResource(R.string.learner_peak_dia_title), style = MaterialTheme.typography.titleMedium)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.learner_peak_dia_live), modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                Switch(checked = status.peakDiaLiveOn, onCheckedChange = { on -> if (on) confirm = true else onLive(false) })
            }
            if (status.peakDiaLiveOn) status.peakDiaLive?.let { l ->
                Text(stringResource(R.string.learner_peak_dia_live_state, l.peakMin, l.diaH, l.profilePeakMin, l.profileDiaH), style = MaterialTheme.typography.bodyMedium)
                if (l.appliedAt > 0) Text(stringResource(R.string.learner_peak_dia_live_applied, dateUtil.dateAndTimeString(l.appliedAt)), style = MaterialTheme.typography.bodySmall)
            }
            status.lastPeakDia?.let { r ->
                Text(stringResource(R.string.learner_peak_dia_peak, r.peakMin, r.profilePeakMin), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.learner_peak_dia_dia, r.diaH, r.profileDiaH), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.learner_peak_dia_steps, r.accepted, r.cleanSteps, r.totalSteps), style = MaterialTheme.typography.bodySmall)
                if (r.worthALook) Text(stringResource(R.string.learner_peak_dia_look), fontWeight = FontWeight.SemiBold)
            } ?: Text(stringResource(R.string.learner_peak_dia_none), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.learner_peak_dia_rule), style = MaterialTheme.typography.bodySmall)
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.learner_peak_dia_live)) },
        text = { Text(stringResource(R.string.learner_peak_dia_live_confirm)) },
        confirmButton = {
            TextButton(onClick = {
                confirm = false
                onLive(true)
            }) { Text(stringResource(R.string.learner_aimi_basal_turn_on)) }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.learner_cancel)) } }
    )
}

/** The percentage card (safety): what it saw, its rule, a proposal with "Внести" / "Отказаться", or the hint. */
@Composable
private fun PctSection(status: Status, onAccept: () -> Unit, onRefuse: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
            Text(stringResource(R.string.learner_pct_title), style = MaterialTheme.typography.titleMedium)
            status.lastPct?.let { Text(stringResource(R.string.learner_pct_seen, it.first, it.second), style = MaterialTheme.typography.bodyMedium) }
            Text(stringResource(R.string.learner_pct_rule), style = MaterialTheme.typography.bodySmall)
            status.pctProposal?.let { p ->
                Text(stringResource(R.string.learner_pct_change, p.from, p.to), fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(AapsSpacing.medium)) {
                    Button(onClick = { confirm = true }, enabled = !status.busy) { Text(stringResource(R.string.learner_accept)) }
                    OutlinedButton(onClick = onRefuse, enabled = !status.busy) { Text(stringResource(R.string.learner_refuse)) }
                }
                if (confirm) AlertDialog(
                    onDismissRequest = { confirm = false },
                    title = { Text(stringResource(R.string.learner_pct_title)) },
                    text = { Text(stringResource(R.string.learner_pct_change, p.from, p.to), fontWeight = FontWeight.SemiBold) },
                    confirmButton = {
                        TextButton(onClick = {
                            confirm = false
                            onAccept()
                        }) { Text(stringResource(R.string.learner_accept)) }
                    },
                    dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.learner_cancel)) } }
                )
            } ?: run {
                if (status.lastPct?.third == true) Text(stringResource(R.string.learner_pct_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}
