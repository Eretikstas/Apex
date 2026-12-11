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
import app.aaps.plugins.learner.DayScore
import app.aaps.plugins.learner.HighCause
import app.aaps.plugins.learner.HighEvent
import app.aaps.plugins.learner.HourSource
import app.aaps.plugins.learner.HypoCause
import app.aaps.plugins.learner.HypoEvent
import app.aaps.plugins.learner.JournalEntry
import app.aaps.plugins.learner.JournalKind
import app.aaps.plugins.learner.LearnerHint
import app.aaps.plugins.learner.LearnerHintKind
import app.aaps.plugins.learner.LearnerPlugin
import app.aaps.plugins.learner.LearnerPlugin.Status
import app.aaps.plugins.learner.ObservedIsf
import app.aaps.plugins.learner.R
import app.aaps.plugins.learner.aimi.AimiBasalStatus
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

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
        onAimiSwitch = plugin::setAimiBasal,
        onUndo = plugin::undo,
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
    onPeakDiaLive: (Boolean) -> Unit = {},
    onUndo: (JournalEntry) -> Unit = {}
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
        HintsSection(status.hints)
        HyposSection(status.hypos)
        HighsSection(status.highs)
        ObservedIsfSection(status.observedIsf)
        DayScoreSection(status.dayScores)
        JournalSection(status.journal, status.busy, onUndo)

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

private const val MGDL_PER_MMOL = 18.016

/** The lows of the last 7 days: how many of each cause, then the newest first. Report only. */
@Composable
private fun HyposSection(hypos: List<HypoEvent>) {
    val dateUtil = LocalDateUtil.current
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
            Text(stringResource(R.string.learner_hypos_title, hypos.size), style = MaterialTheme.typography.titleMedium)
            if (hypos.isEmpty()) Text(stringResource(R.string.learner_hypos_none), style = MaterialTheme.typography.bodyMedium)
            hypos.groupingBy { it.cause }.eachCount().entries.sortedByDescending { it.value }.forEach { (cause, count) ->
                Text(stringResource(R.string.learner_hypos_count, stringResource(causeName(cause)), count), fontWeight = FontWeight.SemiBold)
            }
            if (hypos.isNotEmpty()) {
                Text(
                    stringResource(R.string.learner_hypos_after, hypos.count { it.severe }, hypos.count { it.rebound }, hypos.count { it.slowRecovery }),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            hypos.asReversed().take(HYPOS_SHOWN).forEach { h ->
                Text(
                    stringResource(R.string.learner_hypo_row, dateUtil.dateAndTimeString(h.start), h.minMgdl / MGDL_PER_MMOL, h.minutes, stringResource(causeName(h.cause))),
                    style = MaterialTheme.typography.bodySmall
                )
                val peak = h.reboundPeakMgdl
                if (peak != null) {
                    val recovery = h.recoveryMinutes
                    Text(
                        if (recovery != null) stringResource(R.string.learner_hypo_after_row, peak / MGDL_PER_MMOL, recovery)
                        else stringResource(R.string.learner_hypo_after_row_no_recovery, peak / MGDL_PER_MMOL),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
            Text(stringResource(R.string.learner_hypos_rule), style = MaterialTheme.typography.bodySmall)
        }
    }
}

private const val HYPOS_SHOWN = 15

/** AIMI: the four advisor rules over the last 7 days. Hints only. */
@Composable
private fun HintsSection(hints: List<LearnerHint>) {
    if (hints.isEmpty()) return
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
            Text(stringResource(R.string.learner_hints_title), style = MaterialTheme.typography.titleMedium)
            hints.forEach { h ->
                val text = when (h.kind) {
                    LearnerHintKind.MANY_LOWS   -> stringResource(R.string.learner_hint_many_lows, h.pct, h.pct2)
                    LearnerHintKind.LOW_TIR     -> stringResource(R.string.learner_hint_low_tir, h.pct)
                    LearnerHintKind.MANY_HIGHS  -> stringResource(R.string.learner_hint_many_highs, h.pct)
                    LearnerHintKind.BASAL_HEAVY -> stringResource(R.string.learner_hint_basal_heavy, h.pct)
                }
                Text(text, style = MaterialTheme.typography.bodyMedium)
            }
            Text(stringResource(R.string.learner_hints_rule), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** AIMI: the real ISF that clean falls of glucose show, next to the ISF of the profile. Report only. */
@Composable
private fun ObservedIsfSection(isf: ObservedIsf?) {
    if (isf == null) return
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
            Text(stringResource(R.string.learner_isf_title), style = MaterialTheme.typography.titleMedium)
            val median = isf.medianMgdl
            if (median == null) Text(stringResource(R.string.learner_isf_none, isf.windows), style = MaterialTheme.typography.bodyMedium)
            else Text(stringResource(R.string.learner_isf_value, median / MGDL_PER_MMOL, isf.profileMgdl / MGDL_PER_MMOL, isf.windows), fontWeight = FontWeight.SemiBold)
            isf.nightMedianMgdl?.let { Text(stringResource(R.string.learner_isf_night, it / MGDL_PER_MMOL, isf.nightWindows), style = MaterialTheme.typography.bodySmall) }
            isf.dayMedianMgdl?.let { Text(stringResource(R.string.learner_isf_day, it / MGDL_PER_MMOL, isf.dayWindows), style = MaterialTheme.typography.bodySmall) }
            Text(stringResource(R.string.learner_isf_rule), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/**
 * The causal map of the highs of the last 7 days: for each likely cause, how many highs and how long over 10.0, then the
 * newest highs with their cause (and a second one when it is strong too). Report only.
 */
@Composable
private fun HighsSection(highs: List<HighEvent>) {
    val dateUtil = LocalDateUtil.current
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
            Text(stringResource(R.string.learner_highs_title, highs.size), style = MaterialTheme.typography.titleMedium)
            if (highs.isEmpty()) Text(stringResource(R.string.learner_highs_none), style = MaterialTheme.typography.bodyMedium)
            highs.groupBy { it.cause }.entries.sortedByDescending { e -> e.value.sumOf { it.minutes } }.forEach { (cause, list) ->
                val minutes = list.sumOf { it.minutes }
                Text(
                    stringResource(R.string.learner_highs_count, stringResource(highCauseName(cause)), list.size, minutes / 60, minutes % 60),
                    fontWeight = FontWeight.SemiBold
                )
            }
            highs.asReversed().take(HIGHS_SHOWN).forEach { h ->
                val second = h.second
                Text(
                    if (second != null)
                        stringResource(
                            R.string.learner_high_row_two, dateUtil.dateAndTimeString(h.start), h.peakMgdl / MGDL_PER_MMOL, h.minutes,
                            stringResource(highCauseName(h.cause)), (h.confidence * 100).roundToInt(), stringResource(highCauseName(second))
                        )
                    else
                        stringResource(
                            R.string.learner_high_row, dateUtil.dateAndTimeString(h.start), h.peakMgdl / MGDL_PER_MMOL, h.minutes,
                            stringResource(highCauseName(h.cause)), (h.confidence * 100).roundToInt()
                        ),
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Text(stringResource(R.string.learner_highs_rule), style = MaterialTheme.typography.bodySmall)
        }
    }
}

private const val HIGHS_SHOWN = 15

private fun highCauseName(cause: HighCause): Int = when (cause) {
    HighCause.MEAL_BOLUSED     -> R.string.learner_high_cause_meal_bolused
    HighCause.MEAL_NO_BOLUS    -> R.string.learner_high_cause_meal_no_bolus
    HighCause.MEAL_NOT_ENTERED -> R.string.learner_high_cause_meal_not_entered
    HighCause.LONG_MEAL        -> R.string.learner_high_cause_long_meal
    HighCause.DAWN             -> R.string.learner_high_cause_dawn
    HighCause.AFTER_LOW        -> R.string.learner_high_cause_after_low
    HighCause.RESISTANCE       -> R.string.learner_high_cause_resistance
    HighCause.OLD_CANNULA      -> R.string.learner_high_cause_old_cannula
    HighCause.SENSOR           -> R.string.learner_high_cause_sensor
    HighCause.UNKNOWN          -> R.string.learner_high_cause_unknown
}

private fun causeName(cause: HypoCause): Int = when (cause) {
    HypoCause.SENSOR     -> R.string.learner_cause_sensor
    HypoCause.REBOUND    -> R.string.learner_cause_rebound
    HypoCause.MEAL_BOLUS -> R.string.learner_cause_meal_bolus
    HypoCause.SMB        -> R.string.learner_cause_smb
    HypoCause.CANNULA    -> R.string.learner_cause_cannula
    HypoCause.FASTING    -> R.string.learner_cause_fasting
    HypoCause.OTHER      -> R.string.learner_cause_other
}

/** The day score of the last days, newest first. */
@Composable
private fun DayScoreSection(scores: List<DayScore>) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
            Text(stringResource(R.string.learner_day_title), style = MaterialTheme.typography.titleMedium)
            if (scores.isEmpty()) Text(stringResource(R.string.learner_day_none), style = MaterialTheme.typography.bodyMedium)
            scores.asReversed().forEach { d ->
                Text(
                    stringResource(
                        R.string.learner_day_row, LocalDate.ofEpochDay(d.day).format(DateTimeFormatter.ofPattern("dd.MM")),
                        d.inRangePct, d.lowPct, d.highPct, d.cvPct, d.meanMgdl / MGDL_PER_MMOL, d.lows, d.swings
                    ),
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Text(stringResource(R.string.learner_day_rule), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** The journal: what the learner changed (and the switches), newest first, with "Откатить" for the newest of each kind. */
@Composable
private fun JournalSection(journal: List<JournalEntry>, busy: Boolean, onUndo: (JournalEntry) -> Unit) {
    val dateUtil = LocalDateUtil.current
    var confirm by remember { mutableStateOf<JournalEntry?>(null) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
            Text(stringResource(R.string.learner_journal_title), style = MaterialTheme.typography.titleMedium)
            if (journal.isEmpty()) Text(stringResource(R.string.learner_journal_none), style = MaterialTheme.typography.bodyMedium)
            val newestOfKind = journal.filter { !it.undone }.groupBy { it.kind }.mapValues { it.value.last() }.values.toSet()
            journal.asReversed().forEach { e ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
                    Text(
                        stringResource(if (e.undone) R.string.learner_journal_row_undone else R.string.learner_journal_row, dateUtil.dateAndTimeString(e.at), journalText(e)),
                        modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall
                    )
                    if (e in newestOfKind) OutlinedButton(onClick = { confirm = e }, enabled = !busy) { Text(stringResource(R.string.learner_undo)) }
                }
            }
        }
    }
    confirm?.let { e ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(stringResource(R.string.learner_undo)) },
            text = { Text(stringResource(R.string.learner_undo_confirm, journalText(e))) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    onUndo(e)
                }) { Text(stringResource(R.string.learner_undo)) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.learner_cancel)) } }
        )
    }
}

@Composable
private fun journalText(e: JournalEntry): String = when (e.kind) {
    JournalKind.BASAL             -> stringResource(R.string.learner_journal_basal, e.profileName, e.from.replace(";", ", "), e.to.replace(";", ", "))
    JournalKind.PCT               -> stringResource(R.string.learner_journal_pct, e.from, e.to)
    JournalKind.DURA              -> stringResource(R.string.learner_journal_dura, e.from, e.to)
    JournalKind.PEAK_DIA          -> stringResource(R.string.learner_journal_peak_dia, e.from.replace("|", " / "), e.to.replace("|", " / "))
    JournalKind.AIMI_BASAL_SWITCH -> stringResource(if (e.to == "on") R.string.learner_journal_aimi_on else R.string.learner_journal_aimi_off)
    JournalKind.PEAK_DIA_SWITCH   -> stringResource(if (e.to == "on") R.string.learner_journal_peak_dia_on else R.string.learner_journal_peak_dia_off)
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
