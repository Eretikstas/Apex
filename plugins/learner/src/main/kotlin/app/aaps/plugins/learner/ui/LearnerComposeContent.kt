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
import app.aaps.plugins.learner.DayPart
import app.aaps.plugins.learner.WeekStats
import app.aaps.plugins.learner.LearnerMemory
import app.aaps.plugins.learner.SensorHintKind
import app.aaps.plugins.learner.LowPredictEngine
import app.aaps.plugins.learner.HypoSizeEngine
import app.aaps.plugins.learner.LowMealHintEngine
import app.aaps.plugins.learner.LearnerAdvisors
import app.aaps.plugins.learner.SplitEnd
import app.aaps.plugins.learner.SplitWait
import app.aaps.plugins.learner.SplitBolusRunner
import app.aaps.plugins.learner.MealType
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.text.KeyboardOptions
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
import app.aaps.core.ui.compose.navigation.LocalPluginNavigationRequest
import app.aaps.core.ui.compose.navigation.NavigationRequest
import app.aaps.core.ui.compose.ToolbarConfig
import app.aaps.plugins.learner.ai.advisor.meal.toAimiImage
import app.aaps.plugins.learner.ai.advisor.meal.ui.AimiMealAdvisorScreen
import app.aaps.plugins.learner.ai.advisor.meal.ui.MealAdvisorCameraCapture
import app.aaps.plugins.learner.AuditVerdict
import app.aaps.plugins.learner.BasalChange
import app.aaps.plugins.learner.Confidence
import app.aaps.plugins.learner.LearnCheck
import app.aaps.plugins.learner.DayScore
import app.aaps.plugins.learner.HighCause
import app.aaps.plugins.learner.HighEvent
import app.aaps.plugins.learner.HourSource
import app.aaps.plugins.learner.HypoCause
import app.aaps.plugins.learner.PeakDiaCardEngine
import app.aaps.plugins.learner.HypoEvent
import app.aaps.plugins.learner.JournalEntry
import app.aaps.plugins.learner.JournalKind
import app.aaps.plugins.learner.LearnerHint
import app.aaps.plugins.learner.LearnerHintKind
import app.aaps.plugins.learner.LearnerPlugin
import app.aaps.plugins.learner.LearnerPlugin.Status
import app.aaps.plugins.learner.CrCard
import app.aaps.plugins.learner.CrSkip
import app.aaps.plugins.learner.CrSlot
import app.aaps.plugins.learner.GuardKind
import app.aaps.plugins.learner.GuardStat
import app.aaps.plugins.learner.AdviceWhy
import app.aaps.plugins.learner.AutoIsfAdvisorCard
import app.aaps.plugins.learner.AutoIsfSetting
import app.aaps.plugins.learner.BasalVerdict
import app.aaps.plugins.learner.CrLiveWhy
import app.aaps.plugins.learner.IsfFactor
import app.aaps.plugins.learner.IsfGroup
import app.aaps.plugins.learner.IsfPart
import app.aaps.plugins.learner.ObservedIsf
import app.aaps.plugins.learner.RealIsf
import app.aaps.plugins.learner.RealIsfEngine
import app.aaps.plugins.learner.PredictionErrorEngine
import app.aaps.plugins.learner.R
import app.aaps.plugins.learner.aimi.AimiBasalStatus
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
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
    var page by remember { mutableStateOf(LearnerPage.MAIN) }
    if (page == LearnerPage.MEAL) {
        AimiMealAdvisorScreen(
            preferences = plugin.preferences,
            persistenceLayer = plugin.persistenceLayer,
            profileFunction = plugin.profileFunction,
            aapsLogger = plugin.aapsLogger,
            cameraCapture = { onCaptured, onError, onCancel ->
                MealAdvisorCameraCapture(
                    aapsLogger = plugin.aapsLogger,
                    onCaptured = { bitmap -> onCaptured(bitmap.toAimiImage()) },
                    onError = onError,
                    onCancel = onCancel,
                )
            },
            analyzeImage = plugin.foodRecognition::estimateCarbsFromImage,
            onBack = { page = LearnerPage.MAIN },
        )
        return
    }
    val status by plugin.status.collectAsStateWithLifecycle()
    val aimi by plugin.aimiBasal.status.collectAsStateWithLifecycle()
    val split by plugin.split.state.collectAsStateWithLifecycle()
    val advisors by plugin.advisors.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        plugin.aimiBasal.refresh()
        plugin.refreshStatus()
    }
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
        onRefusePct = plugin::refusePct,
        onAcceptCr = plugin::acceptCr,
        onRefuseCr = plugin::refuseCr,
        onTransferHours = plugin::transferHours,
        onMealPhoto = { page = LearnerPage.MEAL },
        auditorReport = plugin::auditorReport,
        split = split,
        onSplitOn = plugin.split::setOn,
        onSplitFastOn = plugin.split::setFastOn,
        onSplitPreview = plugin.split::preview,
        onSplitStart = plugin.split::startMeal,
        onSplitCancel = plugin.split::cancel,
        advisors = advisors,
        onLowPred = plugin.advisors::setLowPred,
        onLowMeal = plugin.advisors::setLowMeal,
        onSensor = plugin.advisors::setSensor,
        onCannula = plugin.advisors::setCannula,
        onSpecialStart = plugin::startSpecial,
        onSpecialEnd = plugin::endSpecial,
        onNsHints = plugin::setNsHints
    )
}

/** The pages of the learner screen: the main list, and the AIMI tools opened from it. */
private enum class LearnerPage { MAIN, MEAL }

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
    onUndo: (JournalEntry) -> Unit = {},
    onAcceptCr: () -> Unit = {},
    onRefuseCr: () -> Unit = {},
    onTransferHours: () -> Unit = {},
    onMealPhoto: () -> Unit = {},
    auditorReport: () -> String = { "" },
    split: SplitBolusRunner.State = SplitBolusRunner.State(),
    onSplitOn: (Boolean) -> Unit = {},
    onSplitFastOn: (Boolean) -> Unit = {},
    onSplitPreview: (Double, MealType) -> Unit = { _, _ -> },
    onSplitStart: () -> Unit = {},
    onSplitCancel: () -> Unit = {},
    advisors: LearnerAdvisors.State = LearnerAdvisors.State(),
    onLowPred: (Boolean) -> Unit = {},
    onLowMeal: (Boolean) -> Unit = {},
    onSensor: (Boolean) -> Unit = {},
    onCannula: (Boolean) -> Unit = {},
    onSpecialStart: () -> Unit = {},
    onSpecialEnd: () -> Unit = {},
    onNsHints: (Boolean) -> Unit = {}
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

        OurSettingsSection(status)
        SplitSection(split, onSplitOn, onSplitFastOn, onSplitPreview, onSplitStart, onSplitCancel)
        SplitReportSection(split)
        AdvisorsSection(advisors, onLowPred, onLowMeal, onSensor, onCannula)
        NsHintsSection(status.nsHintsOn, onNsHints)
        WeeklySection(status)
        MemorySection(status, onSpecialStart, onSpecialEnd)
        AiSection(onMealPhoto, auditorReport)
        LearnedSection(status, aimi)
        PctSection(status, onAcceptPct, onRefusePct)
        CrSection(status, onAcceptCr, onRefuseCr)
        DuraSection(status, onAcceptDura, onRefuseDura)
        PeakDiaSection(status, onPeakDiaLive)
        AimiBasalSection(aimi, onAimiSwitch, onAimiMax)
        HintsSection(status.hints)
        HyposSection(status.hypos)
        HighsSection(status.highs)
        GuardsSection(status.guards, status.conflicts)
        SelfCheckSection(status)
        ObservedIsfSection(status.observedIsf)
        RealIsfSection(status.realIsf)
        AutoIsfAdvisorSection(status.autoIsfAdvice)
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
            // The hours as a proposal for the profile (user 12.12): "Внести" then asks once more.
            Text(stringResource(R.string.learner_transfer_rule), style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = onTransferHours, enabled = !status.busy) { Text(stringResource(R.string.learner_transfer)) }
        }
    }
}

/** Our settings in one place (user 12.12): the state of every switch we added and a button to all of them. */
@Composable
private fun OurSettingsSection(status: Status) {
    val navigate = LocalPluginNavigationRequest.current
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
            Text(stringResource(R.string.learner_our_settings), style = MaterialTheme.typography.titleMedium)
            status.ours.forEach { s ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(s.name), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Text(
                        stringResource(if (s.on) R.string.learner_our_on else R.string.learner_our_off),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (s.on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(stringResource(R.string.learner_our_rule), style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { navigate(NavigationRequest.PluginPreferences(LearnerPlugin::class.simpleName.orEmpty())) }) {
                Text(stringResource(R.string.learner_our_open))
            }
        }
    }
}

/** The AIMI AI tools (our port): the meal photo. The provider and key are in "Our settings" → AI. */
@Composable
private fun AiSection(onMealPhoto: () -> Unit, auditorReport: () -> String) {
    var report by remember { mutableStateOf<String?>(null) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
            Text(stringResource(R.string.learner_our_ai), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.learner_ai_rule), style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = onMealPhoto) { Text(stringResource(R.string.learner_ai_meal_photo)) }
            Text(stringResource(R.string.learner_ai_auditor_rule), style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { report = if (report == null) auditorReport() else null }) {
                Text(stringResource(if (report == null) R.string.learner_ai_auditor_show else R.string.learner_ai_auditor_hide))
            }
            report?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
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
            // The real ISF for today's profile: each fall against the profile ISF in effect then.
            isf.ratio?.let { Text(stringResource(R.string.learner_isf_today, it * isf.profileMgdl / MGDL_PER_MMOL, it * 100.0), style = MaterialTheme.typography.bodyMedium) }
            if (isf.excludedAutoIsf > 0) Text(stringResource(R.string.learner_isf_excluded, isf.excludedAutoIsf), style = MaterialTheme.typography.bodySmall)
            if (isf.excludedNoProfile > 0) Text(stringResource(R.string.learner_isf_no_profile, isf.excludedNoProfile), style = MaterialTheme.typography.bodySmall)
            if (isf.windows > 0) CheckLines(isf.check, isf = true)
            Text(stringResource(R.string.learner_isf_rule), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** The AIMI advisor idea on AutoISF settings, and the SMB bursts in fast rises (AIMI `RiseCeilingGuard`). Text only. */
@Composable
private fun AutoIsfAdvisorSection(card: AutoIsfAdvisorCard?) {
    if (card == null) return
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
            Text(stringResource(R.string.learner_aisf_adv_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.learner_aisf_adv_week, card.below70Pct, card.above180Pct, card.lows, card.smbLows), style = MaterialTheme.typography.bodyMedium)
            val b = card.bursts
            if (b.bursts.isEmpty()) Text(stringResource(R.string.learner_aisf_adv_no_bursts), style = MaterialTheme.typography.bodySmall)
            else Text(
                stringResource(
                    R.string.learner_aisf_adv_bursts, b.bursts.size, b.bursts.sumOf { it.units }, b.bursts.count { it.lowAfter }, b.burstLowPct ?: 0.0,
                    b.otherRuns, b.otherLowPct ?: 0.0
                ),
                style = MaterialTheme.typography.bodySmall
            )
            if (card.advice.isEmpty()) Text(stringResource(R.string.learner_aisf_adv_none), fontWeight = FontWeight.SemiBold)
            else {
                Text(stringResource(adviceWhy(card.advice.first().why)), fontWeight = FontWeight.SemiBold)
                card.advice.forEach { a ->
                    Text(stringResource(R.string.learner_aisf_adv_row, stringResource(settingName(a.setting)), a.now, a.to), style = MaterialTheme.typography.bodyMedium)
                }
            }
            Text(stringResource(R.string.learner_aisf_adv_rule), style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun adviceWhy(w: AdviceWhy): Int = when (w) {
    AdviceWhy.LOWS_WITH_SMB  -> R.string.learner_aisf_adv_why_smb_lows
    AdviceWhy.SMB_BURSTS     -> R.string.learner_aisf_adv_why_bursts
    AdviceWhy.HIGHS_FEW_LOWS -> R.string.learner_aisf_adv_why_highs
}

private fun settingName(s: AutoIsfSetting): Int = when (s) {
    AutoIsfSetting.SMB_DELIVERY_RATIO      -> R.string.learner_aisf_set_ratio
    AutoIsfSetting.SMB_MAX_RANGE_EXTENSION -> R.string.learner_aisf_set_range
    AutoIsfSetting.MAX_SMB_MINUTES         -> R.string.learner_aisf_set_smb_min
    AutoIsfSetting.UAM_MAX_SMB_MINUTES     -> R.string.learner_aisf_set_uam_min
    AutoIsfSetting.IOB_THRESHOLD           -> R.string.learner_aisf_set_iob_th
    AutoIsfSetting.AUTOISF_MAX             -> R.string.learner_aisf_set_max
}

/** The real ISF with the drift taken off: drift by part of day, real ISF against the used one, the forward check. */
@Composable
private fun RealIsfSection(isf: RealIsf?) {
    if (isf == null) return
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
            Text(stringResource(R.string.learner_risf_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.learner_risf_drift_head), fontWeight = FontWeight.SemiBold)
            isf.drift.forEach { d ->
                val part = stringResource(partName(d.part))
                val v = d.mgdlPer5
                val text = when {
                    v == null   -> stringResource(R.string.learner_risf_drift_few, part, d.steps, RealIsfEngine.MIN_DRIFT_STEPS)
                    d.reliable  -> stringResource(R.string.learner_risf_drift_row, part, perHour(v), perHour(d.low ?: v), perHour(d.high ?: v), d.steps)
                    else        -> stringResource(R.string.learner_risf_drift_unsure, part, perHour(v), perHour(d.low ?: v), perHour(d.high ?: v), d.steps)
                }
                Text(text, style = MaterialTheme.typography.bodySmall)
            }
            Text(stringResource(R.string.learner_risf_drift_note), style = MaterialTheme.typography.bodySmall)
            if (isf.basal.isNotEmpty()) {
                Text(stringResource(R.string.learner_risf_basal_head), fontWeight = FontWeight.SemiBold)
                isf.basal.forEach { b ->
                    val part = stringResource(partName(b.part))
                    val verdict = stringResource(verdictName(b.verdict))
                    val uph = b.driftUph
                    val card = b.cardPct
                    val text = when {
                        uph != null && card != null -> stringResource(R.string.learner_risf_basal_row, part, uph, b.driftPct ?: 0.0, card, verdict)
                        uph != null                 -> stringResource(R.string.learner_risf_basal_row_no_card, part, uph, b.driftPct ?: 0.0, verdict)
                        card != null                -> stringResource(R.string.learner_risf_basal_row_no_drift, part, card, verdict)
                        else                        -> stringResource(R.string.learner_risf_basal_row_none, part)
                    }
                    Text(text, style = MaterialTheme.typography.bodySmall)
                }
            }
            val all = isf.all.ratio
            if (all == null) Text(stringResource(R.string.learner_risf_none), style = MaterialTheme.typography.bodyMedium)
            else {
                Text(stringResource(R.string.learner_risf_all, isf.falls, all * 100.0), fontWeight = FontWeight.SemiBold)
                Text(stringResource(R.string.learner_risf_parts_head), style = MaterialTheme.typography.bodyMedium)
                IsfPart.entries.forEach { p -> isf.parts[p]?.let { GroupLine(stringResource(partName(p)), it) } }
                val factors = IsfFactor.entries.mapNotNull { f -> isf.factors[f]?.takeIf { it.falls > 0 }?.let { f to it } }
                if (factors.isNotEmpty()) {
                    Text(stringResource(R.string.learner_risf_factors_head), style = MaterialTheme.typography.bodyMedium)
                    factors.forEach { (f, g) -> GroupLine(stringResource(factorName(f)), g) }
                }
            }
            val fw = isf.forward
            Text(
                when {
                    fw == null || fw.checked < RealIsfEngine.FORWARD_MIN_CHECKED -> stringResource(R.string.learner_risf_forward_none)
                    fw.trusted -> stringResource(R.string.learner_risf_forward_ok, fw.checked, fw.errAsIsMgdl / MGDL_PER_MMOL, fw.errPartMgdl / MGDL_PER_MMOL)
                    else       -> stringResource(R.string.learner_risf_forward_bad, fw.checked, fw.errAsIsMgdl / MGDL_PER_MMOL, fw.errPartMgdl / MGDL_PER_MMOL)
                },
                style = MaterialTheme.typography.bodyMedium
            )
            Text(stringResource(R.string.learner_risf_rule), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun GroupLine(name: String, g: IsfGroup) {
    val r = g.ratio ?: return
    val text = when {
        g.enough                      -> stringResource(R.string.learner_risf_group, name, r * 100.0, g.falls)
        g.falls < RealIsfEngine.ENOUGH -> stringResource(R.string.learner_risf_group_few, name, r * 100.0, g.falls, RealIsfEngine.ENOUGH)
        else                          -> stringResource(R.string.learner_risf_group_spread, name, r * 100.0, g.falls)
    }
    Text(text, style = MaterialTheme.typography.bodySmall)
}

/** mg/dL per 5 min to mmol/L per hour. */
private fun perHour(mgdlPer5: Double): Double = mgdlPer5 * 12.0 / MGDL_PER_MMOL

private fun partName(p: IsfPart): Int = when (p) {
    IsfPart.NIGHT   -> R.string.learner_part_night
    IsfPart.MORNING -> R.string.learner_part_morning
    IsfPart.DAY     -> R.string.learner_part_day
    IsfPart.EVENING -> R.string.learner_part_evening
}

private fun verdictName(v: BasalVerdict): Int = when (v) {
    BasalVerdict.BOTH_MORE  -> R.string.learner_risf_basal_both_more
    BasalVerdict.BOTH_LESS  -> R.string.learner_risf_basal_both_less
    BasalVerdict.BOTH_OK    -> R.string.learner_risf_basal_both_ok
    BasalVerdict.DISAGREE   -> R.string.learner_risf_basal_disagree
    BasalVerdict.DRIFT_ONLY -> R.string.learner_risf_basal_drift_only
    BasalVerdict.CARD_ONLY  -> R.string.learner_risf_basal_card_only
    BasalVerdict.NO_DATA    -> R.string.learner_risf_basal_no_data
}

private fun factorName(f: IsfFactor): Int = when (f) {
    IsfFactor.BG   -> R.string.learner_factor_bg
    IsfFactor.ACCE -> R.string.learner_factor_acce
    IsfFactor.PP   -> R.string.learner_factor_pp
    IsfFactor.DURA -> R.string.learner_factor_dura
    IsfFactor.NONE -> R.string.learner_factor_none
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
    JournalKind.CR                -> stringResource(R.string.learner_journal_cr, e.profileName, e.from.replace(";", ", "), e.to.replace(";", ", "))
}

private fun crLiveWhyText(w: CrLiveWhy): Int = when (w) {
    CrLiveWhy.FEW_MEALS      -> R.string.learner_cr_why_few
    CrLiveWhy.NOT_CONFIRMED  -> R.string.learner_cr_why_not_confirmed
    CrLiveWhy.DRIFT          -> R.string.learner_cr_why_drift
    CrLiveWhy.LOW_CONFIDENCE -> R.string.learner_cr_why_low_confidence
    CrLiveWhy.STRONGER_OFF   -> R.string.learner_cr_why_stronger_off
    CrLiveWhy.MANY_LOWS      -> R.string.learner_cr_why_many_lows
    CrLiveWhy.AT_AIM         -> R.string.learner_cr_why_at_aim
    CrLiveWhy.WAITING        -> R.string.learner_cr_why_waiting
    CrLiveWhy.MOVING         -> R.string.learner_cr_why_moving
}

private fun crSlotName(slot: CrSlot): Int = when (slot) {
    CrSlot.MORNING -> R.string.learner_cr_slot_morning
    CrSlot.DAY     -> R.string.learner_cr_slot_day
    CrSlot.EVENING -> R.string.learner_cr_slot_evening
    CrSlot.NIGHT   -> R.string.learner_cr_slot_night
}

private fun crSkipName(skip: CrSkip): Int = when (skip) {
    CrSkip.SMALL      -> R.string.learner_cr_skip_small
    CrSkip.NO_BOLUS   -> R.string.learner_cr_skip_no_bolus
    CrSkip.OVERLAP    -> R.string.learner_cr_skip_overlap
    CrSkip.AFTER_LOW  -> R.string.learner_cr_skip_after_low
    CrSkip.GAPS       -> R.string.learner_cr_skip_gaps
    CrSkip.CANNULA    -> R.string.learner_cr_skip_cannula
    CrSkip.NO_MEASURE -> R.string.learner_cr_skip_no_measure
    CrSkip.NO_PROFILE -> R.string.learner_cr_skip_no_profile
}

private fun guardName(kind: GuardKind): Int = when (kind) {
    GuardKind.CALM_AFTER_LOW  -> R.string.learner_guard_calm_low
    GuardKind.CALM_AFTER_MEAL -> R.string.learner_guard_calm_meal
    GuardKind.STACKING_BRAKE  -> R.string.learner_guard_stacking
    GuardKind.BASAL_STOP      -> R.string.learner_guard_basal_stop
    GuardKind.NGR_BOOST       -> R.string.learner_guard_ngr
    GuardKind.BOOSTS_OFF      -> R.string.learner_guard_boosts_off
    GuardKind.BASAL_CEILING   -> R.string.learner_guard_ceiling
}

private fun confidenceName(c: Confidence): Int = when (c) {
    Confidence.LOW    -> R.string.learner_conf_low
    Confidence.MEDIUM -> R.string.learner_conf_medium
    Confidence.HIGH   -> R.string.learner_conf_high
}

/** The learner's check of one CR result: confidence, spread, the check on the newer meals, drift, profile history. */
@Composable
private fun CheckLines(check: LearnCheck, isf: Boolean = false) {
    // The CR check counts its error in units of insulin, the ISF check in mg/dL (shown in mmol/L).
    val scale = if (isf) MGDL_PER_MMOL else 1.0
    val verdict = when (check.confirmed) {
        true  -> stringResource(if (isf) R.string.learner_isf_check_confirmed else R.string.learner_check_confirmed, check.errUsedU / scale, check.errLearnedU / scale)
        false -> stringResource(if (isf) R.string.learner_isf_check_not_confirmed else R.string.learner_check_not_confirmed, check.errUsedU / scale, check.errLearnedU / scale)
        null  -> stringResource(if (isf) R.string.learner_isf_check_few else R.string.learner_check_few)
    }
    Text(stringResource(R.string.learner_check_row, stringResource(confidenceName(check.confidence)), check.spreadPct, verdict), style = MaterialTheme.typography.bodySmall)
    if (check.drift) Text(stringResource(if (isf) R.string.learner_isf_check_drift else R.string.learner_check_drift), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    if (check.profileChanged) Text(stringResource(if (isf) R.string.learner_isf_check_profile_changed else R.string.learner_check_profile_changed), style = MaterialTheme.typography.bodySmall)
}

/** Self-check (user 12.12), report only: change audit, prediction error, delivery observer. */
@Composable
private fun SelfCheckSection(status: Status) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
            Text(stringResource(R.string.learner_selfcheck_title), style = MaterialTheme.typography.titleMedium)
            // Change audit
            val audit = status.audit
            if (audit == null) Text(stringResource(R.string.learner_audit_none), style = MaterialTheme.typography.bodyMedium)
            else {
                val b = audit.before
                val a = audit.after
                Text(stringResource(R.string.learner_audit_change, journalText(audit.entry), audit.daysAfter), style = MaterialTheme.typography.bodyMedium)
                if (b != null && a != null) Text(stringResource(R.string.learner_audit_numbers, b.inRangePct, a.inRangePct, b.lowPct, a.lowPct), style = MaterialTheme.typography.bodySmall)
                val verdictText = when (audit.verdict) {
                    AuditVerdict.WAIT   -> R.string.learner_audit_wait
                    AuditVerdict.BETTER -> R.string.learner_audit_better
                    AuditVerdict.SAME   -> R.string.learner_audit_same
                    AuditVerdict.WORSE  -> R.string.learner_audit_worse
                }
                Text(
                    stringResource(verdictText), style = MaterialTheme.typography.bodyMedium,
                    color = if (audit.verdict == AuditVerdict.WORSE) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                )
            }
            // Prediction error
            val pred = status.prediction
            if (pred == null) Text(stringResource(R.string.learner_pred_none), style = MaterialTheme.typography.bodyMedium)
            else {
                Text(stringResource(R.string.learner_pred_row, pred.maeMgdl / MGDL_PER_MMOL, pred.biasMgdl / MGDL_PER_MMOL, pred.n), style = MaterialTheme.typography.bodyMedium)
                if (pred.biasMgdl >= PredictionErrorEngine.BIAS_HINT_MGDL) {
                    Text(stringResource(R.string.learner_pred_high), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
            // Delivery observer
            val d = status.delivery
            if (d == null) Text(stringResource(R.string.learner_delivery_none), style = MaterialTheme.typography.bodyMedium)
            else {
                Text(stringResource(R.string.learner_delivery_row, d.days, d.smbAsked, d.smbMissed, d.smbExtra, d.tbrAsked, d.tbrMissed), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.learner_delivery_stages, d.smbDoseDiffers, d.notPumpConfirmed, d.notNsSynced), style = MaterialTheme.typography.bodySmall)
                Text(
                    stringResource(if (d.problem) R.string.learner_delivery_problem else R.string.learner_delivery_ok), style = MaterialTheme.typography.bodySmall,
                    color = if (d.problem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                )
            }
            Text(stringResource(R.string.learner_selfcheck_rule), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/**
 * The CR card: the real CR of clean meals by part of the day next to the CR the loop used, what the quality filter
 * dropped and why, and a proposal with "Внести" / "Отказаться" when there is one.
 */
@Composable
private fun CrSection(status: Status, onAccept: () -> Unit, onRefuse: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
            Text(stringResource(R.string.learner_cr_title), style = MaterialTheme.typography.titleMedium)
            val card = status.cr
            if (card == null) Text(stringResource(R.string.learner_cr_none), style = MaterialTheme.typography.bodyMedium)
            else {
                card.groups.forEach { g ->
                    val real = g.realCr
                    if (real == null || g.meals < 4) Text(stringResource(R.string.learner_cr_row_few, stringResource(crSlotName(g.slot)), g.meals, g.usedCr), style = MaterialTheme.typography.bodyMedium)
                    else Text(stringResource(R.string.learner_cr_row, stringResource(crSlotName(g.slot)), real, g.usedCr, g.meals, g.lowMeals), style = MaterialTheme.typography.bodyMedium)
                    if (g.meals > 0) CheckLines(g.check)
                }
                Text(crSkippedText(card), style = MaterialTheme.typography.bodySmall)
            }
            // Dynamic CR (user 12.12): the multiplier of each part of the day, used by the loop or only shown.
            Text(
                stringResource(if (status.crLiveOn) R.string.learner_cr_live_on else R.string.learner_cr_live_off),
                style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold
            )
            val live = status.crLive
            if (live == null) Text(stringResource(R.string.learner_cr_live_none), style = MaterialTheme.typography.bodySmall)
            else live.forEach { (slot, m) ->
                Text(stringResource(R.string.learner_cr_live_row, stringResource(crSlotName(slot)), m, (m - 1.0) * 100.0), style = MaterialTheme.typography.bodyMedium)
                status.crLiveWhy[slot]?.let { Text(stringResource(crLiveWhyText(it)), style = MaterialTheme.typography.bodySmall) }
            }
            Text(stringResource(R.string.learner_cr_rule), style = MaterialTheme.typography.bodySmall)
            status.crProposal?.let { p ->
                Text(stringResource(R.string.learner_cr_change, stringResource(crSlotName(p.slot)), p.realCr, p.usedCr, p.meals), fontWeight = FontWeight.SemiBold)
                p.changes.forEach { Text(stringResource(R.string.learner_cr_hour, it.hour, it.from, it.to), style = MaterialTheme.typography.bodyMedium) }
                Row(horizontalArrangement = Arrangement.spacedBy(AapsSpacing.medium)) {
                    Button(onClick = { confirm = true }, enabled = !status.busy) { Text(stringResource(R.string.learner_accept)) }
                    OutlinedButton(onClick = onRefuse, enabled = !status.busy) { Text(stringResource(R.string.learner_refuse)) }
                }
                if (confirm) AlertDialog(
                    onDismissRequest = { confirm = false },
                    title = { Text(stringResource(R.string.learner_cr_title)) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
                            p.changes.forEach { Text(stringResource(R.string.learner_cr_hour, it.hour, it.from, it.to), fontWeight = FontWeight.SemiBold) }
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
            }
        }
    }
}

@Composable
private fun crSkippedText(card: CrCard): String {
    val parts = CrSkip.entries.mapNotNull { s -> card.skipped[s]?.takeIf { it > 0 }?.let { stringResource(R.string.learner_cr_skip_item, stringResource(crSkipName(s)), it) } }
    return if (parts.isEmpty()) stringResource(R.string.learner_cr_used, card.used)
    else stringResource(R.string.learner_cr_used_skipped, card.used, parts.joinToString(", "))
}

/** How often each AIMI protection acted in the last 7 days, and how often a low followed within 3 h. Report only. */
@Composable
private fun GuardsSection(guards: List<GuardStat>, conflicts: Int) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
            Text(stringResource(R.string.learner_guards_title), style = MaterialTheme.typography.titleMedium)
            if (guards.none { it.episodes > 0 }) Text(stringResource(R.string.learner_guards_none), style = MaterialTheme.typography.bodyMedium)
            else guards.forEach { g -> Text(stringResource(R.string.learner_guards_row, stringResource(guardName(g.kind)), g.episodes, g.lowsAfter), style = MaterialTheme.typography.bodyMedium) }
            Text(
                stringResource(R.string.learner_guards_conflicts, conflicts), style = MaterialTheme.typography.bodyMedium,
                color = if (conflicts > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
            )
            Text(stringResource(R.string.learner_guards_rule), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** "What was learned": the live basal, peak / DIA, real ISF and real CR in one place. View only, nothing changes here. */
@Composable
private fun LearnedSection(status: Status, aimi: AimiBasalStatus) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
            Text(stringResource(R.string.learner_learned_title), style = MaterialTheme.typography.titleMedium)
            Text(
                if (aimi.enabled) stringResource(R.string.learner_learned_basal_on, aimi.used) else stringResource(R.string.learner_learned_basal_off, aimi.combined),
                style = MaterialTheme.typography.bodyMedium
            )
            val live = status.peakDiaLive.takeIf { status.peakDiaLiveOn }
            when {
                live != null              -> Text(stringResource(R.string.learner_learned_peak_dia_live, live.peakMin, live.diaH, live.profilePeakMin, live.profileDiaH), style = MaterialTheme.typography.bodyMedium)
                status.lastPeakDia != null -> status.lastPeakDia?.let { r -> Text(stringResource(R.string.learner_learned_peak_dia, r.peakMin, r.diaH, r.profilePeakMin, r.profileDiaH), style = MaterialTheme.typography.bodyMedium) }
                else                      -> Text(stringResource(R.string.learner_learned_peak_dia_none), style = MaterialTheme.typography.bodyMedium)
            }
            val isf = status.observedIsf
            val median = isf?.medianMgdl
            if (isf != null && median != null) Text(stringResource(R.string.learner_learned_isf, median / MGDL_PER_MMOL, isf.profileMgdl / MGDL_PER_MMOL), style = MaterialTheme.typography.bodyMedium)
            else Text(stringResource(R.string.learner_learned_isf_none), style = MaterialTheme.typography.bodyMedium)
            val crs = status.cr?.groups?.filter { it.realCr != null && it.meals >= 4 }.orEmpty()
            if (crs.isEmpty()) Text(stringResource(R.string.learner_learned_cr_none), style = MaterialTheme.typography.bodyMedium)
            else crs.forEach { g -> Text(stringResource(R.string.learner_learned_cr, stringResource(crSlotName(g.slot)), g.realCr ?: 0.0, g.usedCr), style = MaterialTheme.typography.bodyMedium) }
            Text(stringResource(R.string.learner_learned_rule), style = MaterialTheme.typography.bodySmall)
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
                Text(
                    stringResource(
                        R.string.learner_peak_dia_live_progress,
                        abs(l.peakMin - l.profilePeakMin), PeakDiaCardEngine.LIVE_PEAK_STEP_MIN,
                        abs(l.diaH - l.profileDiaH), PeakDiaCardEngine.LIVE_DIA_STEP_H,
                        dateUtil.dateString(LocalDate.ofEpochDay(l.day).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli())
                    ),
                    style = MaterialTheme.typography.bodySmall
                )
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

/**
 * The split meal bolus (gives insulin): the switch asks first; carbs and the meal type; a calculated dose shown before
 * anything is given; then "give the first part"; a waiting rest with why it waits and "cancel the rest".
 */
@Composable
private fun SplitSection(
    state: SplitBolusRunner.State,
    onSwitch: (Boolean) -> Unit,
    onFastSwitch: (Boolean) -> Unit,
    onPreview: (Double, MealType) -> Unit,
    onStart: () -> Unit,
    onCancel: () -> Unit
) {
    val dateUtil = LocalDateUtil.current
    var askOn by remember { mutableStateOf(false) }
    var askFast by remember { mutableStateOf(false) }
    var carbsText by remember { mutableStateOf("") }
    var type by remember { mutableStateOf(MealType.NORMAL) }
    var confirm by remember { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.learner_split_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Switch(checked = state.on, onCheckedChange = { on -> if (on) askOn = true else onSwitch(false) })
            }
            Text(stringResource(R.string.learner_split_rule), style = MaterialTheme.typography.bodySmall)
            if (state.message.isNotEmpty()) Text(state.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            if (!state.on) return@Column
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.learner_split_fast_title), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Switch(checked = state.fastOn, onCheckedChange = { on -> if (on) askFast = true else onFastSwitch(false) })
            }
            Text(stringResource(R.string.learner_split_fast_rule), style = MaterialTheme.typography.bodySmall)
            state.plan?.let { p ->
                Text(
                    stringResource(R.string.learner_split_waiting, dateUtil.timeString(p.madeAt), p.firstU, p.restU),
                    fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary
                )
                state.waitReason?.let { Text(stringResource(it.text()), style = MaterialTheme.typography.bodySmall) }
                OutlinedButton(onClick = onCancel) { Text(stringResource(R.string.learner_split_cancel)) }
                return@Column
            }
            OutlinedTextField(
                value = carbsText, onValueChange = { v -> carbsText = v.filter { it.isDigit() }.take(3) },
                label = { Text(stringResource(R.string.learner_split_carbs)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true
            )
            Row(horizontalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
                MealType.entries.forEach { t ->
                    FilterChip(
                        selected = type == t, onClick = { type = t },
                        label = {
                            Text(
                                stringResource(t.text())
                            )
                        }
                    )
                }
            }
            val carbs = carbsText.toDoubleOrNull() ?: 0.0
            Button(onClick = { onPreview(carbs, type); confirm = true }, enabled = carbs >= 5.0 && carbs <= 120.0 && !state.busy) {
                Text(stringResource(R.string.learner_split_calc))
            }
            state.preview?.takeIf { confirm }?.let { p ->
                AlertDialog(
                    onDismissRequest = { confirm = false },
                    title = { Text(stringResource(R.string.learner_split_title)) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
                            if (LowMealHintEngine.lowNow(state.previewBgMgdl))
                                Text(
                                    stringResource(R.string.learner_split_low_now, (state.previewBgMgdl ?: 0.0) / MGDL_PER_MMOL),
                                    fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error
                                )
                            Text(stringResource(R.string.learner_split_confirm, p.carbsG, p.totalU, p.firstU, p.restU))
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            confirm = false
                            onStart()
                        }) { Text(stringResource(R.string.learner_split_give)) }
                    },
                    dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.learner_cancel)) } }
                )
            }
        }
    }
    if (askOn) AlertDialog(
        onDismissRequest = { askOn = false },
        title = { Text(stringResource(R.string.learner_split_title)) },
        text = { Text(stringResource(R.string.learner_split_ask_on)) },
        confirmButton = {
            TextButton(onClick = {
                askOn = false
                onSwitch(true)
            }) { Text(stringResource(R.string.learner_split_turn_on)) }
        },
        dismissButton = { TextButton(onClick = { askOn = false }) { Text(stringResource(R.string.learner_cancel)) } }
    )
    if (askFast) AlertDialog(
        onDismissRequest = { askFast = false },
        title = { Text(stringResource(R.string.learner_split_fast_title)) },
        text = { Text(stringResource(R.string.learner_split_fast_ask)) },
        confirmButton = {
            TextButton(onClick = {
                askFast = false
                onFastSwitch(true)
            }) { Text(stringResource(R.string.learner_split_turn_on)) }
        },
        dismissButton = { TextButton(onClick = { askFast = false }) { Text(stringResource(R.string.learner_cancel)) } }
    )
}

/** The advisors: four switches (text only) and what each one knows now. */
@Composable
private fun AdvisorsSection(
    state: LearnerAdvisors.State,
    onLowPred: (Boolean) -> Unit,
    onLowMeal: (Boolean) -> Unit,
    onSensor: (Boolean) -> Unit,
    onCannula: (Boolean) -> Unit
) {
    val dateUtil = LocalDateUtil.current
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
            Text(stringResource(R.string.learner_advisors_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.learner_advisors_rule), style = MaterialTheme.typography.bodySmall)
            AdvisorSwitch(R.string.learner_low_pred_title, R.string.learner_low_pred_rule, state.lowPredOn, onLowPred)
            if (state.lowPredChecked > 0)
                Text(
                    stringResource(R.string.learner_low_pred_learned, state.lowPredTrue, state.lowPredChecked, state.lowPredMarginMgdl / MGDL_PER_MMOL),
                    style = MaterialTheme.typography.bodySmall
                )
            state.lastWarningAt?.let { Text(stringResource(R.string.learner_low_pred_last, dateUtil.dateAndTimeString(it)), style = MaterialTheme.typography.bodySmall) }
            Text(
                state.hypoSize?.let { stringResource(R.string.learner_hypo_size, it.risePerGMgdl / MGDL_PER_MMOL, it.treatments, HypoSizeEngine.suggest(it, LowPredictEngine.LOW_MGDL)) }
                    ?: stringResource(R.string.learner_hypo_size_none),
                style = MaterialTheme.typography.bodySmall
            )
            AdvisorSwitch(R.string.learner_low_meal_title, R.string.learner_low_meal_rule, state.lowMealOn, onLowMeal)
            state.lowMeal?.let {
                Text(
                    stringResource(R.string.learner_why_low_meal, (it.bgMgdl ?: 0.0) / MGDL_PER_MMOL),
                    fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary
                )
            }
            AdvisorSwitch(R.string.learner_sensor_title, R.string.learner_sensor_rule, state.sensorOn, onSensor)
            state.sensorHint?.let { h ->
                Text(
                    when (h.kind) {
                        SensorHintKind.FIRST_HOURS -> stringResource(R.string.learner_sensor_last_first_hours, dateUtil.dateAndTimeString(h.changeAt))
                        SensorHintKind.JUMP        ->
                            stringResource(R.string.learner_sensor_last_jump, dateUtil.dateAndTimeString(h.at), (h.fromMgdl ?: 0.0) / MGDL_PER_MMOL, (h.toMgdl ?: 0.0) / MGDL_PER_MMOL)
                    },
                    fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary
                )
            }
            AdvisorSwitch(R.string.learner_cannula_title, R.string.learner_cannula_rule, state.cannulaOn, onCannula)
            state.cannulaStats?.let { st ->
                st.bands.filter { it.steps > 0 }.forEach { b ->
                    Text(
                        if (b.toH != null) stringResource(R.string.learner_cannula_band, b.fromH, b.toH, b.highPct, b.steps / STEPS_PER_DAY)
                        else stringResource(R.string.learner_cannula_band_open, b.fromH, b.highPct, b.steps / STEPS_PER_DAY),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Text(
                    if (st.learned) stringResource(R.string.learner_cannula_learned, st.hintFromH) else stringResource(R.string.learner_cannula_not_learned, st.hintFromH),
                    style = MaterialTheme.typography.bodySmall
                )
            }
            state.cannulaHint?.let {
                Text(stringResource(R.string.learner_cannula_now, it.ageH, it.highPct), fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

/** Important hints also go to Nightscout as announcements (the user's switch). */
@Composable
private fun NsHintsSection(on: Boolean, onSwitch: (Boolean) -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
            AdvisorSwitch(R.string.learner_ns_title, R.string.learner_ns_rule, on, onSwitch)
        }
    }
}

/** The weekly digest (this week against the week before) and the night target card. Report only. */
@Composable
private fun WeeklySection(status: Status) {
    val w = status.weekly ?: return
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
            Text(stringResource(R.string.learner_weekly_title), style = MaterialTheme.typography.titleMedium)
            if (w.thisWeek.readings > 0) {
                Text(stringResource(R.string.learner_weekly_goals, w.goalsMet, w.goals), fontWeight = FontWeight.SemiBold)
                WeekRow(R.string.learner_weekly_this, w.thisWeek)
                if (w.lastWeek.readings > 0) WeekRow(R.string.learner_weekly_last, w.lastWeek)
            }
            status.night?.let { n ->
                Text(stringResource(R.string.learner_night_title), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.learner_night_card, n.nights, n.lowNights, n.highPct), style = MaterialTheme.typography.bodySmall)
                if (n.propose) Text(stringResource(R.string.learner_night_propose), fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun WeekRow(title: Int, s: WeekStats) {
    Text(
        stringResource(title, s.inRangePct, s.low39Pct, s.low30Pct, s.high10Pct, s.cvPct, s.meanMgdl / MGDL_PER_MMOL, s.insulinPerDay, s.hypoGPerDay),
        style = MaterialTheme.typography.bodySmall
    )
}

/** The special day button and what did not work (not proposed again for 14 days). */
@Composable
private fun MemorySection(status: Status, onStart: () -> Unit, onEnd: () -> Unit) {
    val dateUtil = LocalDateUtil.current
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
            Text(stringResource(R.string.learner_special_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.learner_special_rule), style = MaterialTheme.typography.bodySmall)
            val until = status.specialUntil
            if (until != null) {
                Text(stringResource(R.string.learner_special_running, dateUtil.dateAndTimeString(until)), fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                OutlinedButton(onClick = onEnd) { Text(stringResource(R.string.learner_special_end)) }
            } else OutlinedButton(onClick = onStart) { Text(stringResource(R.string.learner_special_start)) }
            if (status.failedKinds.isNotEmpty()) {
                Text(stringResource(R.string.learner_failed_title), style = MaterialTheme.typography.titleSmall)
                status.failedKinds.forEach { (kind, at) ->
                    Text(
                        stringResource(R.string.learner_failed_row, stringResource(kindName(kind)), dateUtil.dateString(at + LearnerMemory.FAILED_MS)),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }
}

private fun kindName(kind: String): Int = when (kind) {
    JournalKind.BASAL.name    -> R.string.learner_kind_basal
    JournalKind.PCT.name      -> R.string.learner_kind_pct
    JournalKind.DURA.name     -> R.string.learner_kind_dura
    JournalKind.CR.name       -> R.string.learner_kind_cr
    JournalKind.PEAK_DIA.name -> R.string.learner_kind_peak_dia
    else                      -> R.string.learner_kind_other
}

@Composable
private fun AdvisorSwitch(title: Int, rule: Int, on: Boolean, onSwitch: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(stringResource(title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = onSwitch)
    }
    Text(stringResource(rule), style = MaterialTheme.typography.bodySmall)
}

private const val STEPS_PER_DAY = 288.0

/** The last split meals with the glucose after them, and the first share proposals (only shown). */
@Composable
private fun SplitReportSection(state: SplitBolusRunner.State) {
    if (state.report.isEmpty()) return
    val dateUtil = LocalDateUtil.current
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(AapsSpacing.large), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
            Text(stringResource(R.string.learner_split_report_title), style = MaterialTheme.typography.titleMedium)
            if (state.proposals.isEmpty()) Text(stringResource(R.string.learner_split_proposals_none), style = MaterialTheme.typography.bodySmall)
            state.proposals.forEach { p ->
                Text(
                    stringResource(
                        R.string.learner_split_proposal, stringResource(p.part.text()), stringResource(p.type.text()), p.from * 100.0, p.to * 100.0,
                        p.meals, p.lowPct, p.highPct
                    ),
                    fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary
                )
            }
            state.report.forEach { o ->
                val m = o.meal
                Text(
                    stringResource(
                        R.string.learner_split_report_row, dateUtil.dateAndTimeString(m.madeAt), stringResource(m.type.text()), m.carbsG, m.firstU, m.restU,
                        stringResource(m.end.text()), mmolOrDash(o.bg2hMgdl), mmolOrDash(o.bg4hMgdl), mmolOrDash(o.minMgdl), mmolOrDash(o.maxMgdl)
                    ),
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

private fun mmolOrDash(mgdl: Double?): String = mgdl?.let { String.format(Locale.getDefault(), "%.1f", it / MGDL_PER_MMOL) } ?: "–"

private fun MealType.text(): Int = when (this) {
    MealType.FAST   -> R.string.learner_split_type_fast
    MealType.NORMAL -> R.string.learner_split_type_normal
    MealType.SLOW   -> R.string.learner_split_type_slow
}

private fun DayPart?.text(): Int = when (this) {
    null              -> R.string.learner_split_part_all
    DayPart.MORNING   -> R.string.learner_split_part_morning
    DayPart.DAY       -> R.string.learner_split_part_day
    DayPart.EVENING   -> R.string.learner_split_part_evening
    DayPart.NIGHT     -> R.string.learner_split_part_night
}

private fun SplitEnd.text(): Int = when (this) {
    SplitEnd.WAITING   -> R.string.learner_split_end_waiting
    SplitEnd.FULL      -> R.string.learner_split_end_full
    SplitEnd.GIVEN     -> R.string.learner_split_end_given
    SplitEnd.COVERED   -> R.string.learner_split_end_covered
    SplitEnd.DROPPED   -> R.string.learner_split_end_dropped
    SplitEnd.CANCELLED -> R.string.learner_split_end_cancelled
    SplitEnd.FELL      -> R.string.learner_split_end_fell
}

private fun SplitWait.text(): Int = when (this) {
    SplitWait.TOO_EARLY         -> R.string.learner_split_wait_early
    SplitWait.LOW               -> R.string.learner_split_wait_low
    SplitWait.FALLING           -> R.string.learner_split_wait_falling
    SplitWait.NO_FOOD_SEEN      -> R.string.learner_split_wait_no_food
    SplitWait.AFTER_LOW         -> R.string.learner_split_wait_after_low
    SplitWait.NO_LOOP           -> R.string.learner_split_wait_no_loop
    SplitWait.LOOP_PREDICTS_LOW -> R.string.learner_split_wait_loop_low
}
