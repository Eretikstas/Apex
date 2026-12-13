package app.aaps.plugins.learner

import app.aaps.core.data.model.data.Block
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.ue.Action
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.aps.LoopNote
import app.aaps.core.interfaces.aps.LoopNotes
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginBaseWithPreferences
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventSplitMealStart
import app.aaps.plugins.learner.ai.advisor.meal.FoodRecognitionService
import app.aaps.plugins.learner.ai.llm.gemini.GeminiModelResolver
import app.aaps.plugins.learner.ai.utils.AimiHttp
import app.aaps.core.interfaces.profile.ProfileRepository
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.DoubleNonKey
import app.aaps.core.keys.LongNonKey
import app.aaps.core.keys.StringKey
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.objects.runningMode.RunningModeGuard
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.objects.wizard.DynamicCr
import app.aaps.core.keys.IntKey as PrefIntKey
import app.aaps.core.keys.KeysStrings
import app.aaps.core.ui.compose.icons.IcStats
import app.aaps.core.ui.compose.preference.PreferenceSubScreenDef
import app.aaps.plugins.learner.aimi.AimiBasalRunner
import app.aaps.plugins.learner.ai.advisor.auditor.AutoIsfAuditorRunner
import app.aaps.plugins.learner.ai.advisor.auditor.ui.AuditorReportFormatter
import app.aaps.core.objects.learner.LearnerAuditorFactors
import app.aaps.plugins.learner.ui.LearnerComposeContent
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntKey
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * The learner, first part: the basal card (advisor). Every 4 days at 06:00 it measures the basal need of each hour from
 * clean hours of the last 14 days (`BasalCardEngine`, the rules tested on the body model). When an hour needs a change on two
 * cards in a row it makes a proposal with two buttons: "Внести" edits the active profile in place (same name, no copy)
 * and switches to it at 100 %, "Отказаться" drops it. Nothing is changed without the user's tap; refusals are not
 * remembered, so the same change may be proposed again later.
 */
@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@IntKey(560)
@SingleIn(AppScope::class)
@Inject
class LearnerPlugin(
    override val rh: ResourceHelper,
    aapsLogger: AAPSLogger,
    notificationManager: NotificationManager,
    private val prefs: Preferences,
    private val history: LearnerHistory,
    val profileFunction: ProfileFunction,
    private val profileRepository: ProfileRepository,
    private val dateUtil: DateUtil,
    private val loopNotes: LoopNotes,
    /** The live AIMI basal learner (off unless the user turns it on). */
    val aimiBasal: AimiBasalRunner,
    /** For the AIMI meal photo (our port of the AIMI meal advisor). */
    val persistenceLayer: PersistenceLayer,
    private val geminiModelResolver: GeminiModelResolver,
    private val aimiHttp: AimiHttp,
    /** Our port of the AIMI AI auditor, run on each AutoISF result (off unless the user turns it on). */
    private val auditorRunner: AutoIsfAuditorRunner,
    /** For the split meal bolus (gives insulin, off by default). */
    loop: Loop,
    commandQueue: CommandQueue,
    runningModeGuard: RunningModeGuard,
    /** For the split box of the bolus wizard (`EventSplitMealStart`). */
    private val rxBus: RxBus,
) : PluginBaseWithPreferences(
    PluginDescription()
        .mainType(PluginType.GENERAL)
        .setDefault(true)
        .composeContent { plugin -> LearnerComposeContent(plugin as LearnerPlugin) }
        .icon(IcStats)
        .pluginName(TextRef.AndroidRes(R.string.learner_name))
        .description(TextRef.AndroidRes(R.string.learner_description)),
    LearnerStringNonKey.entries, aapsLogger, rh, prefs, notificationManager
) {

    /**
     * Our settings in one place (user 12.12): all switches we added, so they need not be found all over AAPS. The same
     * keys stay in the AutoISF settings too; the live AIMI basal and peak / DIA learners are switched on the learner
     * screen itself (with their confirm and journal).
     */
    override fun getPreferenceScreenContent() = PreferenceSubScreenDef(
        key = "learner_our_settings",
        titleResId = R.string.learner_our_settings,
        items = listOf(
            PreferenceSubScreenDef(
                key = "learner_our_protections",
                title = KeysStrings.pref_title_autoisf_aimi_protections,
                items = listOf(
                    BooleanKey.ApsAutoIsfCalmAfterLow,
                    BooleanKey.ApsAutoIsfCalmAfterMeal,
                    PrefIntKey.ApsAutoIsfCalmAfterMealMinutes,
                    BooleanKey.ApsAutoIsfStackingBrake,
                    BooleanKey.ApsAutoIsfBasalStackCap,
                    BooleanKey.ApsAutoIsfSoftMaxDelta,
                )
            ),
            PreferenceSubScreenDef(
                key = "learner_our_cr",
                titleResId = R.string.learner_our_cr,
                items = listOf(BooleanKey.ApsAutoIsfDynamicCr, BooleanKey.ApsAutoIsfDynamicCrStronger)
            ),
            PreferenceSubScreenDef(
                key = "learner_our_ai",
                titleResId = R.string.learner_our_ai,
                items = listOf(
                    StringKey.AimiAdvisorProvider,
                    StringKey.AimiAdvisorOpenAIKey,
                    StringKey.AimiAdvisorGeminiKey,
                    StringKey.AimiAdvisorDeepSeekKey,
                    StringKey.AimiAdvisorClaudeKey,
                    StringKey.AimiAdvisorClaudeModel,
                    BooleanKey.AimiAuditorEnabled,
                    StringKey.AimiAuditorMode,
                    PrefIntKey.AimiAuditorMaxPerHour,
                    PrefIntKey.AimiAuditorTimeoutSeconds,
                    PrefIntKey.AimiAuditorMinConfidence,
                    BooleanKey.AimiAuditorProfileFactors,
                )
            ),
            PreferenceSubScreenDef(
                key = "learner_our_night_growth",
                title = KeysStrings.pref_title_autoisf_night_growth,
                items = listOf(
                    BooleanKey.ApsAutoIsfNightGrowth,
                    PrefIntKey.ApsAutoIsfNightGrowthAge,
                    PrefIntKey.ApsAutoIsfNightGrowthStart,
                    PrefIntKey.ApsAutoIsfNightGrowthEnd,
                    DoubleKey.ApsAutoIsfNightGrowthMaxIobExtra,
                )
            ),
        ),
        icon = IcStats
    )

    /** The AIMI meal photo: the AI provider and key from the settings above (`StringKey.AimiAdvisorProvider`). */
    val foodRecognition: FoodRecognitionService by lazy { FoodRecognitionService(geminiModelResolver, prefs, aapsLogger, aimiHttp) }

    /** One of our switches and whether it is on, for the overview card of the learner screen. */
    data class OurSwitch(val name: Int, val on: Boolean)

    data class Status(
        val lastCardAt: Long = 0L,
        val nextCardAt: Long = 0L,
        val proposal: BasalProposal? = null,
        val duraProposal: DuraProposal? = null,
        /** The last dura card: flat highs and lows in percent. */
        val lastDura: Pair<Double, Double>? = null,
        val dura: Double = 0.0,
        val hours: List<HourResult> = emptyList(),
        val message: String = "",
        val busy: Boolean = false,
        val pctProposal: PctProposal? = null,
        /** The last percentage card: highs, lows (percent), hint to try more than 100 %. */
        val lastPct: Triple<Double, Double, Boolean>? = null,
        /** The last peak / DIA card (report only). */
        val lastPeakDia: PeakDiaResult? = null,
        /** The live peak / DIA learner: on or off, and its state. */
        val peakDiaLiveOn: Boolean = false,
        val peakDiaLive: PeakDiaLive? = null,
        /** The lows of the last 7 days with their cause, the day scores and the journal of changes. */
        val hypos: List<HypoEvent> = emptyList(),
        val dayScores: List<DayScore> = emptyList(),
        val journal: List<JournalEntry> = emptyList(),
        /** AIMI: the real ISF of clean falls, and the four advisor hints. Report only. */
        val observedIsf: ObservedIsf? = null,
        val realIsf: RealIsf? = null,
        val autoIsfAdvice: AutoIsfAdvisorCard? = null,
        val hints: List<LearnerHint> = emptyList(),
        /** The highs of the last 7 days with their likely cause (the AIMI causal map idea). Report only. */
        val highs: List<HighEvent> = emptyList(),
        /** The CR card: real CR by part of the day (report), and a waiting proposal. */
        val cr: CrCard? = null,
        val crProposal: CrProposal? = null,
        /** Dynamic CR: the CR multiplier of each part of the day (null: not learned yet), and whether the loop uses it. */
        val crLive: Map<CrSlot, Double>? = null,
        /** Why each part of the day's multiplier is where it is. */
        val crLiveWhy: Map<CrSlot, CrLiveWhy> = emptyMap(),
        val crLiveOn: Boolean = false,
        /** Our switches and their state (the "our settings" card). */
        val ours: List<OurSwitch> = emptyList(),
        /** How often each AIMI protection acted in the last 7 days, and lows after. Report only. */
        val guards: List<GuardStat> = emptyList(),
        /** Self-check (user 12.12), report only: protection and boost in one run (should be 0), prediction error,
         *  what the pump really did against what the loop asked, and the audit of the last applied change. */
        val conflicts: Int = 0,
        val prediction: PredictionCheck? = null,
        val delivery: DeliveryCheck? = null,
        val audit: ChangeAudit? = null,
        /** A special day runs until this time (null: none). Its glucose is left out of every card and report. */
        val specialUntil: Long? = null,
        /** Kinds of change judged worse in the last 14 days: not proposed again until then. */
        val failedKinds: Map<String, Long> = emptyMap(),
        /** The weekly digest and the night target card (report only). */
        val weekly: WeeklyDigest? = null,
        val night: NightTargetCard? = null,
        /** Important hints are also written to Nightscout. */
        val nsHintsOn: Boolean = true,
    )

    private val store = LearnerStore(prefs)
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var ticker: Job? = null
    private var aimiTicker: Job? = null
    private var auditorTicker: Job? = null
    private val applying = AtomicBoolean(false)
    @Volatile private var reportsAt = 0L
    @Volatile private var hypos: List<HypoEvent> = emptyList()
    @Volatile private var dayScores: List<DayScore> = emptyList()
    @Volatile private var observedIsf: ObservedIsf? = null
    @Volatile private var realIsf: RealIsf? = null
    private var wizardSplit: Job? = null
    @Volatile private var autoIsfAdvice: AutoIsfAdvisorCard? = null
    @Volatile private var hints: List<LearnerHint> = emptyList()
    @Volatile private var highs: List<HighEvent> = emptyList()
    @Volatile private var weekly: WeeklyDigest? = null
    @Volatile private var night: NightTargetCard? = null
    @Volatile private var cr: CrCard? = null
    @Volatile private var guards: List<GuardStat> = emptyList()
    @Volatile private var conflicts: Int = 0
    @Volatile private var prediction: PredictionCheck? = null
    @Volatile private var delivery: DeliveryCheck? = null
    @Volatile private var audit: ChangeAudit? = null
    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    /** Important hints copied to Nightscout as announcements (the user's switch, on). */
    private val nsHints = NsHints(store, history, dateUtil, aapsLogger)

    /** The split meal bolus (gives insulin, off by default, asks first). */
    val split = SplitBolusRunner(
        store, history, profileFunction, prefs, dateUtil, loopNotes, loop, commandQueue, runningModeGuard, notificationManager, rh, aapsLogger, scope, nsHints
    )

    /** The advisors: low forecast, meal at a low, hypo treatment size, sensor and cannula hints (text only). */
    val advisors = LearnerAdvisors(store, history, loopNotes, notificationManager, dateUtil, rh, aapsLogger, scope, nsHints)

    /**
     * The AI auditor's last report and what AutoISF takes from it now (our port of the AIMI auditor). The factors are
     * shown as AutoISF reads them: only while the auditor is on and the answer is fresh.
     */
    fun auditorReport(): String {
        val now = dateUtil.now()
        val enabled = prefs.get(BooleanKey.AimiAuditorEnabled)
        val doses = LearnerAuditorFactors.doses(
            enabled = enabled,
            smbFactor = prefs.get(DoubleNonKey.LearnerAuditorSmbFactor),
            tbrFactor = prefs.get(DoubleNonKey.LearnerAuditorTbrFactor),
            writtenAt = prefs.get(LongNonKey.LearnerAuditorAt),
            now = now,
        )
        val isfFresh = now - prefs.get(LongNonKey.LearnerAuditorIsfAt) <= LearnerAuditorFactors.MAX_AGE_MS
        val isf = if (enabled && prefs.get(BooleanKey.AimiAuditorProfileFactors) && isfFresh) prefs.get(DoubleNonKey.LearnerAuditorIsfFactor) else 1.0
        val (report, _) = AuditorReportFormatter.buildFullReportMessageWithFallback(rh)
        val state = rh.gs(
            R.string.learner_ai_auditor_state,
            rh.gs(if (enabled) R.string.learner_on else R.string.learner_off),
            prefs.get(StringKey.AimiAuditorMode),
            doses.smb, doses.tbr, isf
        )
        return rh.gs(R.string.learner_ai_auditor_report, state, report)
    }

    /** Our addition (user 11.12): the learner on the main screen toolbar, once per phone. */
    private fun addToQuickLaunchOnce() {
        if (prefs.get(LearnerStringNonKey.QuickLaunchAdded).isNotEmpty()) return
        LearnerQuickLaunch.withLearner(prefs.get(StringNonKey.QuickLaunchActions))?.let { prefs.put(StringNonKey.QuickLaunchActions, it) }
        prefs.put(LearnerStringNonKey.QuickLaunchAdded, "1")
    }

    override suspend fun onStart() {
        super.onStart()
        history.specialDays = store.specialDays
        refresh()
        runCatching { addToQuickLaunchOnce() }.onFailure { aapsLogger.error(LTag.APS, "Learner: quick launch entry failed", it) }
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                runCatching { maybeRunCard() }.onFailure { aapsLogger.error(LTag.APS, "Learner: card failed", it) }
                runCatching { maybeRunPctCard() }.onFailure { aapsLogger.error(LTag.APS, "Learner: percentage card failed", it) }
                runCatching { maybeRunPeakDiaLive() }.onFailure { aapsLogger.error(LTag.APS, "Learner: live peak / DIA failed", it) }
                runCatching { maybeRunReports() }.onFailure { aapsLogger.error(LTag.APS, "Learner: reports failed", it) }
                delay(TICK_MS)
            }
        }
        aimiTicker?.cancel()
        aimiTicker = scope.launch {
            while (isActive) {
                runCatching { aimiBasal.tick() }.onFailure { aapsLogger.error(LTag.APS, "Learner: AIMI basal failed", it) }
                delay(AimiBasalRunner.TICK_MS)
            }
        }
        split.start()
        // The bolus wizard gave the first part of a split meal: the rest is watched here (user 13.12).
        wizardSplit?.cancel()
        wizardSplit = scope.launch {
            rxBus.toFlow(EventSplitMealStart::class).collect { e ->
                runCatching { split.startFromWizard(e.madeAt, if (e.slow) MealType.SLOW else MealType.NORMAL, e.totalU, e.firstU, e.carbsG) }
                    .onFailure { aapsLogger.error(LTag.APS, "Learner: split from the wizard failed", it) }
            }
        }
        advisors.start()
        auditorTicker?.cancel()
        auditorTicker = scope.launch {
            while (isActive) {
                runCatching { auditorRunner.tick() }.onFailure { aapsLogger.error(LTag.APS, "Learner: AI auditor failed", it) }
                delay(AutoIsfAuditorRunner.TICK_MS)
            }
        }
    }

    override suspend fun onStop() {
        ticker?.cancel()
        ticker = null
        aimiTicker?.cancel()
        aimiTicker = null
        auditorTicker?.cancel()
        auditorTicker = null
        wizardSplit?.cancel()
        wizardSplit = null
        split.stop()
        advisors.stop()
        super.onStop()
    }

    /** The card runs at 06:00 local time, 4 days after the last one (the first one at the first 06:00). */
    private suspend fun maybeRunCard() {
        val now = dateUtil.now()
        val hour = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).hour
        if (hour != CARD_HOUR) return
        if (LearnerMemory.specialNow(now, store.specialDays)) return
        val last = store.lastCardAt
        if (last > 0 && now - last < CARD_EVERY_MS - 2 * 3_600_000L) return
        runCard(now)
    }

    private suspend fun runCard(now: Long) {
        val profile = profileFunction.getProfile() ?: return
        val name = profileFunction.getOriginalProfileName()
        val single = profileRepository.profiles.value.firstOrNull { it.name == name } ?: return
        val profileBasal = hourly(single.basal)
        // The running profile has the switch percentage in it (ISF and IC divided by it); the card works on the
        // profile at 100 %, the same as the basal it compares with.
        val pct = (profileFunction.getRequestedProfile()?.percentage ?: 100).coerceAtLeast(1) / 100.0
        val engine = BasalCardEngine(
            isfMgdl = profile.getIsfMgdl("Learner") * pct,
            icG = profile.getIc() * pct,
            peakMin = profile.iCfg.insulinPeakTime / 60_000.0,
            diaH = profile.iCfg.insulinEndTime / 3_600_000.0,
        )
        val steps = history.steps(now, BasalCardEngine.NEED_DAYS)
        val card = engine.card(steps, profileBasal, store.cardState)
        store.cardState = card.state
        store.lastCardAt = now
        store.lastHours = card.hours
        aapsLogger.debug(LTag.APS, "Learner: basal card, ${card.changes.size} changes: ${card.changes}")
        // The dura card looks at the last 7 days of the same history.
        val dura = prefs.get(DoubleKey.ApsAutoIsfDuraWeight)
        val duraCard = DuraCardEngine.card(steps.takeLast(DuraCardEngine.DAYS * STEPS_PER_DAY), dura)
        store.lastDura = Pair(duraCard.flatHighPct, duraCard.lowPct)
        aapsLogger.debug(LTag.APS, "Learner: dura card $duraCard")
        // The peak / DIA card (AIMI estimator) only reports: it never makes a proposal.
        val peakDia = runCatching {
            PeakDiaCardEngine.card(
                // IOB counts insulin above the running basal: the basal of the profile at the percentage that runs now.
                steps = steps.takeLast(PeakDiaCardEngine.DAYS * STEPS_PER_DAY), profileBasal = DoubleArray(24) { profileBasal[it] * pct }, isfMgdl = profile.getIsfMgdl("Learner") * pct,
                profilePeakMin = profile.iCfg.insulinPeakTime / 60_000.0, profileDiaH = profile.iCfg.insulinEndTime / 3_600_000.0,
            )
        }.onFailure { aapsLogger.error(LTag.APS, "Learner: peak / DIA card failed", it) }.getOrNull()
        if (peakDia != null) store.lastPeakDia = peakDia
        aapsLogger.debug(LTag.APS, "Learner: peak / DIA card $peakDia")
        // The CR card (14 days): a proposal for the part of the day with the biggest change.
        val crResult = runCatching { crCard(history.steps(now, CrCardEngine.DAYS)) }.onFailure { aapsLogger.error(LTag.APS, "Learner: CR card failed", it) }.getOrNull()
        crResult?.let { cr = it.second }
        val crProposal = crResult?.let { (crName, crCard, ic) ->
            crCard.proposal?.let { g -> CrProposal(crName, now, g.slot, CrCardEngine.changes(g.slot, ic, g.factor), g.meals, g.realCr ?: 0.0, g.usedCr) }
        }
        aapsLogger.debug(LTag.APS, "Learner: CR card ${crResult?.second}")
        // The live dynamic CR already changes the CR in the loop and the wizard: a CR proposal on top would count twice.
        val liveCr = prefs.get(BooleanKey.ApsAutoIsfDynamicCr)
        // One change at a time: the basal first; nothing new while the last applied change is still judged
        // (a basal, dura or CR change, and also a percentage change: one pause for all of them).
        val basalFailed = failed(JournalKind.BASAL, now)
        val duraFailed = failed(JournalKind.DURA, now)
        val crFailed = failed(JournalKind.CR, now)
        val judging = store.lastAppliedAt > 0 && now - store.lastAppliedAt < CARD_EVERY_MS - 2 * 3_600_000L ||
            store.lastPctAppliedAt > 0 && now - store.lastPctAppliedAt < CHANGE_GAP_MS
        // The live AIMI basal learner already scales the basal in the loop. The history the basal card reads has that
        // scaling in it, so a basal proposal on top would count it twice: no basal proposal while it is on.
        val liveBasal = prefs.get(BooleanKey.LearnerAimiBasal)
        if (liveBasal && card.changes.isNotEmpty()) aapsLogger.debug(LTag.APS, "Learner: basal card held back, the live AIMI basal learner is on")
        when {
            judging                     -> note(rh.gs(R.string.learner_why_judging), now, NOTE_SHORT_MS)
            card.changes.isNotEmpty() && !liveBasal && !basalFailed -> {
                store.proposal = BasalProposal(name, now, card.changes)
                store.duraProposal = null
                store.crProposal = null
                notificationManager.post(NotificationId.AUTOMATION_MESSAGE, rh.gs(R.string.learner_notice_proposal), level = NotificationLevel.INFO)
                nsHints.send("proposal", rh.gs(R.string.learner_notice_proposal))
            }

            duraCard.to != null && !duraFailed -> {
                // One proposal at a time.
                store.proposal = null
                store.crProposal = null
                store.duraProposal = DuraProposal(dura, duraCard.to, now, duraCard.flatHighPct, duraCard.lowPct)
                notificationManager.post(NotificationId.AUTOMATION_MESSAGE, rh.gs(R.string.learner_notice_dura), level = NotificationLevel.INFO)
                nsHints.send("proposal", rh.gs(R.string.learner_notice_dura))
            }

            crProposal != null && !liveCr && !crFailed -> {
                store.crProposal = crProposal
                notificationManager.post(NotificationId.AUTOMATION_MESSAGE, rh.gs(R.string.learner_notice_cr), level = NotificationLevel.INFO)
                nsHints.send("proposal", rh.gs(R.string.learner_notice_cr))
            }

            card.changes.isNotEmpty() && liveBasal -> note(rh.gs(R.string.learner_why_basal_live), now, NOTE_LONG_MS)

            crProposal != null && liveCr -> note(rh.gs(R.string.learner_why_cr_live), now, NOTE_LONG_MS)

            card.changes.isNotEmpty() || duraCard.to != null || crProposal != null -> note(rh.gs(R.string.learner_why_failed_before), now, NOTE_LONG_MS)

            else                        -> note(rh.gs(R.string.learner_why_no_change), now, NOTE_SHORT_MS)
        }
        refresh()
    }

    /**
     * "Внести": the profile of the proposal gets the proposed hours (same profile, edited in place) and is switched to
     * with the percentage and time shift that run now (a 85 % set by the family stays 85 %). While a temporary switch
     * runs nothing is changed: when it ends AAPS goes back to the switch under it, which holds the old basal.
     */
    fun accept() {
        // A second tap while the first runs does nothing.
        if (!applying.compareAndSet(false, true)) return
        setBusy(true)
        scope.launch {
            try {
                applyProposal()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                aapsLogger.error(LTag.APS, "Learner: applying the proposal failed", e)
                finish(rh.gs(R.string.learner_profile_invalid, e.message.orEmpty()))
            } finally {
                applying.set(false)
            }
        }
    }

    private suspend fun applyProposal() {
        val proposal = store.proposal ?: return finish("")
        val running = profileFunction.getRequestedProfile()
        if (running != null && running.duration > 0L) return finish(rh.gs(R.string.learner_wait_temporary))
        val index = profileRepository.profiles.value.indexOfFirst { it.name == proposal.profileName }
        val single = profileRepository.profiles.value.getOrNull(index) ?: return finish(rh.gs(R.string.learner_profile_gone))
        val hours = hourly(single.basal)
        // The profile was edited since the card: the proposal is no longer about the same numbers.
        if (proposal.changes.any { abs(hours[it.hour] - it.from) > 0.005 }) {
            store.proposal = null
            return finish(rh.gs(R.string.learner_profile_changed))
        }
        val edited = single.copy(basal = withHours(single.basal, proposal.changes.associate { it.hour to it.to }))
        val percentage = running?.percentage ?: 100
        val errors = profileRepository.validateStructured(edited) + profileRepository.validatePumpCompatibility(edited, percentage)
        if (errors.isNotEmpty()) return finish(rh.gs(R.string.learner_profile_invalid, errors.joinToString { it.toString() }))
        val saved = profileRepository.replace(index, edited)
        if (saved.isFailure) return finish(rh.gs(R.string.learner_profile_invalid, saved.exceptionOrNull()?.message.orEmpty()))
        val now = dateUtil.now()
        val profileStore = profileRepository.profile.value
        val iCfg = running?.iCfg ?: profileFunction.getProfile()?.iCfg
        val switch = if (profileStore != null && iCfg != null) profileFunction.createProfileSwitch(
            profileStore = profileStore, profileName = proposal.profileName, durationInMinutes = 0, percentage = percentage,
            timeShiftInHours = ((running?.timeshift ?: 0L) / HOUR_MS).toInt(), timestamp = now,
            action = Action.PROFILE_SWITCH, source = Sources.Aaps, note = rh.gs(R.string.learner_switch_note),
            listValues = emptyList(), iCfg = iCfg
        ) else null
        store.proposal = null
        store.lastAppliedAt = now
        store.addJournal(
            JournalEntry(
                now, JournalKind.BASAL, proposal.changes.joinToString(";") { "${it.hour}=${it.from}" },
                proposal.changes.joinToString(";") { "${it.hour}=${it.to}" }, proposal.profileName
            )
        )
        note(rh.gs(R.string.learner_why_applied, proposal.changes.size), now, NOTE_LONG_MS)
        aapsLogger.debug(LTag.APS, "Learner: basal proposal applied to ${proposal.profileName} at $percentage %, switch=${switch != null}")
        finish(rh.gs(if (switch != null) R.string.learner_applied else R.string.learner_saved_no_switch))
    }

    /**
     * The live peak / DIA learner (AIMI mode, switch `BooleanKey.LearnerAimiPeakDia`): once a day from 06:00 the AIMI
     * estimator learns from the last day, starting where it stopped the day before and pulled to its anchor (the curve
     * when live mode started). When the learned curve is 1 min (peak) or 0.1 h (DIA) away from the profile, it is written
     * as the insulin of the profile in force (`createProfileSwitchWithNewInsulin`: also a running temporary switch gets
     * it). Each bolus keeps the curve it was given with, so only new insulin uses the new curve. When the user changed
     * the insulin, it starts again from the new one.
     */
    private suspend fun maybeRunPeakDiaLive() {
        if (!prefs.get(BooleanKey.LearnerAimiPeakDia)) return
        val now = dateUtil.now()
        val local = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault())
        if (local.hour < CARD_HOUR) return
        val today = local.toLocalDate().toEpochDay()
        val old = store.peakDiaLive
        if (old != null && old.day == today) return
        val profile = profileFunction.getProfile() ?: return
        val name = profileFunction.getOriginalProfileName()
        val single = profileRepository.profiles.value.firstOrNull { it.name == name } ?: return
        val iCfg = profile.iCfg
        val curPeak = iCfg.insulinPeakTime / 60_000.0
        val curDia = iCfg.insulinEndTime / 3_600_000.0
        val userChanged = old == null || abs(old.profilePeakMin - curPeak) > 0.01 || abs(old.profileDiaH - curDia) > 0.001
        val start = if (userChanged) PeakDiaLive(curPeak, curDia, curPeak, curDia, curPeak, curDia, today) else old
        val pct = (profileFunction.getRequestedProfile()?.percentage ?: 100).coerceAtLeast(1) / 100.0
        val basal = hourly(single.basal)
        val result = PeakDiaCardEngine.card(
            steps = history.steps(now, 1), profileBasal = DoubleArray(24) { basal[it] * pct }, isfMgdl = profile.getIsfMgdl("Learner") * pct,
            profilePeakMin = curPeak, profileDiaH = curDia, startPeakMin = start.peakMin, startDiaH = start.diaH,
            anchorPeakMin = start.anchorPeakMin, anchorDiaH = start.anchorDiaH,
        )
        var state = start.copy(peakMin = result.peakMin, diaH = result.diaH, day = today)
        aapsLogger.debug(LTag.APS, "Learner: live peak / DIA $state, ${result.accepted} steps")
        if (abs(state.peakMin - curPeak) >= PeakDiaCardEngine.LIVE_PEAK_STEP_MIN || abs(state.diaH - curDia) >= PeakDiaCardEngine.LIVE_DIA_STEP_H) {
            val newCfg = iCfg.copy(insulinPeakTime = Math.round(state.peakMin * 60.0) * 1000L, insulinEndTime = Math.round(state.diaH * 3600.0) * 1000L)
            val whyNot = profileFunction.insulinSwitchRefusal(newCfg)
            if (whyNot == null && profileFunction.createProfileSwitchWithNewInsulin(newCfg, Sources.Aaps)) {
                state = state.copy(profilePeakMin = newCfg.insulinPeakTime / 60_000.0, profileDiaH = newCfg.insulinEndTime / 3_600_000.0, appliedAt = now)
                store.addJournal(JournalEntry(now, JournalKind.PEAK_DIA, peakDiaText(curPeak, curDia), peakDiaText(state.profilePeakMin, state.profileDiaH)))
                note(rh.gs(R.string.learner_why_peak_dia_applied, curPeak, state.profilePeakMin, curDia, state.profileDiaH), now, NOTE_LONG_MS)
                aapsLogger.debug(LTag.APS, "Learner: live peak / DIA written: peak $curPeak -> ${state.profilePeakMin}, DIA $curDia -> ${state.profileDiaH}")
            } else {
                aapsLogger.warn(LTag.APS, "Learner: live peak / DIA not written: $whyNot")
            }
        }
        store.peakDiaLive = state
        refresh()
    }

    /** The screen's switch for the live peak / DIA learner. Turning it on starts again from the curve of the profile. */
    fun setPeakDiaLive(on: Boolean) {
        if (prefs.get(BooleanKey.LearnerAimiPeakDia) != on) store.addJournal(JournalEntry(dateUtil.now(), JournalKind.PEAK_DIA_SWITCH, onOff(!on), onOff(on)))
        prefs.put(BooleanKey.LearnerAimiPeakDia, on)
        if (on) store.peakDiaLive = null
        refresh()
        if (on) scope.launch { runCatching { maybeRunPeakDiaLive() }.onFailure { aapsLogger.error(LTag.APS, "Learner: live peak / DIA failed", it) } }
    }

    /** The screen's switch for the live AIMI basal learner, with a journal entry. */
    fun setAimiBasal(on: Boolean) {
        if (prefs.get(BooleanKey.LearnerAimiBasal) != on) store.addJournal(JournalEntry(dateUtil.now(), JournalKind.AIMI_BASAL_SWITCH, onOff(!on), onOff(on)))
        aimiBasal.setEnabled(on)
        refresh()
    }

    private fun onOff(on: Boolean) = if (on) "on" else "off"

    /** "peak|DIA" for the journal: peak in minutes with 1 decimal, DIA in hours with 2 (dot, any language). */
    private fun peakDiaText(peakMin: Double, diaH: Double) = String.format(Locale.US, "%.1f|%.2f", peakMin, diaH)

    /**
     * "Откатить" in the journal: puts back the value before [entry], only for the newest entry of its kind that is not
     * undone yet, and only when the value now is still the one the entry wrote (else the user changed it since). Basal,
     * percentage and dura go back through the same path as "Внести" (with the same checks), and that is a new entry. The
     * peak / DIA goes back as the insulin of the profile, and the live learner is switched off, or it would write it again.
     */
    fun undo(entry: JournalEntry) {
        val list = store.journal
        val newest = list.lastOrNull { it.kind == entry.kind && !it.undone }
        if (newest != entry) return refresh(rh.gs(R.string.learner_undo_not_newest))
        scope.launch {
            try {
                val now = dateUtil.now()
                val done: Boolean = when (entry.kind) {
                    JournalKind.BASAL             -> {
                        val back = entry.to.split(';').zip(entry.from.split(';')).mapNotNull { (t, f) ->
                            val h = t.substringBefore('=').toIntOrNull() ?: return@mapNotNull null
                            val to = t.substringAfter('=').toDoubleOrNull() ?: return@mapNotNull null
                            val from = f.substringAfter('=').toDoubleOrNull() ?: return@mapNotNull null
                            BasalChange(h, to, from)
                        }
                        store.proposal = BasalProposal(entry.profileName, now, back)
                        applyProposal()
                        // "Внести" writes a new BASAL entry only when it really changed the profile.
                        store.journal.lastOrNull()?.let { it.kind == JournalKind.BASAL && it.at >= now } == true
                    }

                    JournalKind.CR                -> {
                        val back = entry.to.split(';').zip(entry.from.split(';')).mapNotNull { (t, f) ->
                            val h = t.substringBefore('=').toIntOrNull() ?: return@mapNotNull null
                            val to = t.substringAfter('=').toDoubleOrNull() ?: return@mapNotNull null
                            val from = f.substringAfter('=').toDoubleOrNull() ?: return@mapNotNull null
                            BasalChange(h, to, from)
                        }
                        val slot = back.firstOrNull()?.hour?.let { CrSlot.of(it) } ?: CrSlot.DAY
                        store.crProposal = CrProposal(entry.profileName, now, slot, back, 0, 0.0, 0.0)
                        applyCr()
                        store.journal.lastOrNull()?.let { it.kind == JournalKind.CR && it.at >= now } == true
                    }

                    JournalKind.PCT               -> {
                        if ((profileFunction.getRequestedProfile()?.percentage ?: 100).toString() != entry.to) {
                            finish(rh.gs(R.string.learner_undo_changed))
                            false
                        } else {
                            store.pctProposal = PctProposal(entry.to.toInt(), entry.from.toInt(), now, 0.0, 0.0)
                            acceptPct()
                            true
                        }
                    }

                    JournalKind.DURA              -> {
                        if (abs(prefs.get(DoubleKey.ApsAutoIsfDuraWeight) - entry.to.toDouble()) > 0.001) {
                            finish(rh.gs(R.string.learner_undo_changed))
                            false
                        } else {
                            store.duraProposal = DuraProposal(entry.to.toDouble(), entry.from.toDouble(), now, 0.0, 0.0)
                            acceptDura()
                            true
                        }
                    }

                    JournalKind.PEAK_DIA          -> {
                        val iCfg = profileFunction.getProfile()?.iCfg
                        val (toPeak, toDia) = entry.to.split('|').map { it.toDouble() }
                        val (fromPeak, fromDia) = entry.from.split('|').map { it.toDouble() }
                        if (iCfg == null || abs(iCfg.insulinPeakTime / 60_000.0 - toPeak) > 0.05 || abs(iCfg.insulinEndTime / 3_600_000.0 - toDia) > 0.005) {
                            finish(rh.gs(R.string.learner_undo_changed))
                            false
                        } else {
                            prefs.put(BooleanKey.LearnerAimiPeakDia, false)
                            val back = iCfg.copy(insulinPeakTime = Math.round(fromPeak * 60.0) * 1000L, insulinEndTime = Math.round(fromDia * 3600.0) * 1000L)
                            profileFunction.insulinSwitchRefusal(back) == null && profileFunction.createProfileSwitchWithNewInsulin(back, Sources.Aaps)
                        }
                    }

                    JournalKind.AIMI_BASAL_SWITCH -> {
                        aimiBasal.setEnabled(entry.from == "on")
                        true
                    }

                    JournalKind.PEAK_DIA_SWITCH   -> {
                        prefs.put(BooleanKey.LearnerAimiPeakDia, entry.from == "on")
                        true
                    }
                }
                if (done) {
                    store.journal = store.journal.map { if (it == entry) it.copy(undone = true) else it }
                    aapsLogger.debug(LTag.APS, "Learner: undone $entry")
                    refresh(rh.gs(R.string.learner_undo_done))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                aapsLogger.error(LTag.APS, "Learner: undo failed", e)
                finish(rh.gs(R.string.learner_profile_invalid, e.message.orEmpty()))
            }
        }
    }

    /**
     * The reports of the last days (only shown, nothing changes): the cause of each low and the day scores. At most once
     * an hour, from the ticker.
     */
    private suspend fun maybeRunReports(force: Boolean = false) {
        val now = dateUtil.now()
        if (!force && now - reportsAt < REPORT_EVERY_MS) return
        reportsAt = now
        val steps = history.steps(now, DayScoreEngine.DAYS)
        val zone = ZoneId.systemDefault()
        val days = steps.map { Instant.ofEpochMilli(it.time).atZone(zone).toLocalDate().toEpochDay() }
        hypos = HypoCauseEngine.events(steps)
        dayScores = DayScoreEngine.scores(steps, days)
        hints = LearnerHintsEngine.hints(steps)
        highs = HighCauseEngine.events(steps)
        runCatching {
            val two = history.steps(now, WeeklyDigestEngine.DAYS)
            weekly = WeeklyDigestEngine.digest(two)
            night = NightTargetEngine.card(two)
        }.onFailure { aapsLogger.error(LTag.APS, "Learner: weekly digest failed", it) }
        val runs = runCatching { history.apsRuns(now, GuardReportEngine.DAYS) }
            .onFailure { aapsLogger.error(LTag.APS, "Learner: loop runs not read", it) }.getOrDefault(emptyList())
        val reasons = runs.map { it.time to it.reason }
        guards = runCatching { GuardReportEngine.stats(reasons, steps) }
            .onFailure { aapsLogger.error(LTag.APS, "Learner: protection report failed", it) }.getOrDefault(emptyList())
        conflicts = GuardReportEngine.conflicts(reasons)
        if (conflicts > 0) aapsLogger.error(LTag.APS, "Learner: $conflicts loop runs with a protection and a boost at the same time")
        prediction = runCatching { PredictionErrorEngine.check(runs, steps) }
            .onFailure { aapsLogger.error(LTag.APS, "Learner: prediction check failed", it) }.getOrNull()
        delivery = runCatching {
            val from = now - DeliveryCheckEngine.DAYS * 86_400_000L
            val (boluses, tbrs) = history.deliveries(now, DeliveryCheckEngine.DAYS)
            // The last 15 min are left out: what the loop asked just now may still be on its way to the pump.
            val until = now - 900_000L
            DeliveryCheckEngine.check(runs.filter { it.time in from..until }, boluses.filter { it.time <= now - 300_000L }, tbrs, since = from, until = until)
        }.onFailure { aapsLogger.error(LTag.APS, "Learner: delivery check failed", it) }.getOrNull()
        audit = runCatching { changeAudit(now) }.onFailure { aapsLogger.error(LTag.APS, "Learner: change audit failed", it) }.getOrNull()
        val crResult = runCatching { crCard(history.steps(now, CrCardEngine.DAYS)) }.onFailure { aapsLogger.error(LTag.APS, "Learner: CR card failed", it) }.getOrNull()
        cr = crResult?.second
        // Dynamic CR (user 12.12; every report run since 13.12, not only with the 4 day card): the multipliers by part of
        // the day, also with the switch off (then only shown). Each still moves at most 0.05 in 3 days.
        if (now - store.crLiveUpdatedAt >= DYNAMIC_CR_EVERY_MS) crResult?.let { (_, crCard, ic) ->
            runCatching { updateDynamicCr(crCard, ic, now) }.onSuccess { store.crLiveUpdatedAt = now }
                .onFailure { aapsLogger.error(LTag.APS, "Learner: dynamic CR failed", it) }
        }
        observedIsf = runCatching { observedIsf(steps, runs) }.onFailure { aapsLogger.error(LTag.APS, "Learner: observed ISF failed", it) }.getOrNull()
        autoIsfAdvice = runCatching {
            val week = steps.takeLast(AutoIsfAdvisorEngine.DAYS * STEPS_PER_DAY)
            val from = week.firstOrNull()?.time ?: now
            AutoIsfAdvisorEngine.card(week, hypos.filter { it.start >= from }, RiseBurstEngine.report(runs, week), autoIsfSettings())
        }.onFailure { aapsLogger.error(LTag.APS, "Learner: AutoISF advisor failed", it) }.getOrNull()
        realIsf = runCatching { realIsf(now) }.onFailure { aapsLogger.error(LTag.APS, "Learner: real ISF failed", it) }.getOrNull()
        refresh()
    }

    /** The audit of the last applied change; a "worse" verdict is notified once per change. */
    private suspend fun changeAudit(now: Long): ChangeAudit? {
        val entry = ChangeAuditEngine.lastChange(store.journal, now) ?: return null
        // A finished audit does not change any more: no need to read up to 36 days of history again.
        audit?.let { if (it.entry == entry && it.daysAfter >= ChangeAuditEngine.DAYS) return it }
        val days = ((now - entry.at) / 86_400_000L).toInt() + ChangeAuditEngine.DAYS + 1
        val result = ChangeAuditEngine.audit(entry, history.steps(now, days.coerceAtMost(ChangeAuditEngine.MAX_AGE_DAYS + ChangeAuditEngine.DAYS + 1)), now)
        if (result.verdict == AuditVerdict.WORSE && store.auditNotifiedAt != entry.at) {
            store.auditNotifiedAt = entry.at
            notificationManager.post(NotificationId.AUTOMATION_MESSAGE, rh.gs(R.string.learner_audit_notice), level = NotificationLevel.INFO)
            // What did not work: the same kind of change is not proposed again for 14 days.
            store.failedKinds = store.failedKinds.filterValues { now - it < LearnerMemory.FAILED_MS } + (entry.kind.name to now)
            nsHints.send("audit", rh.gs(R.string.learner_audit_notice))
        }
        return result
    }

    /** The AutoISF settings the advisor looks at, as they are now. */
    private fun autoIsfSettings() = AutoIsfSettings(
        smbDeliveryRatio = prefs.get(DoubleKey.ApsAutoIsfSmbDeliveryRatio),
        smbMaxRangeExtension = prefs.get(DoubleKey.ApsAutoIsfSmbMaxRangeExtension),
        maxSmbMinutes = prefs.get(PrefIntKey.ApsMaxMinutesOfBasalToLimitSmb),
        uamMaxSmbMinutes = prefs.get(PrefIntKey.ApsUamMaxMinutesOfBasalToLimitSmb),
        iobThresholdPct = prefs.get(PrefIntKey.ApsAutoIsfIobThPercent),
        autoIsfMax = prefs.get(DoubleKey.ApsAutoIsfMax),
    )

    /** The real ISF with the drift taken off, by part of day and AutoISF factor, with the forward check. Report only. */
    private suspend fun realIsf(now: Long): RealIsf? {
        val profile = profileFunction.getProfile() ?: return null
        val single = profileRepository.profiles.value.firstOrNull { it.name == profileFunction.getOriginalProfileName() } ?: return null
        val pct = (profileFunction.getRequestedProfile()?.percentage ?: 100).coerceAtLeast(1) / 100.0
        val basal = hourly(single.basal)
        return RealIsfEngine.card(
            steps = history.steps(now, RealIsfEngine.DAYS),
            runs = history.isfRuns(now, RealIsfEngine.DAYS),
            profileBasal = DoubleArray(24) { basal[it] * pct },
            profileIsfMgdl = profile.getIsfMgdl("Learner"),
            peakMin = profile.iCfg.insulinPeakTime / 60_000.0,
            diaH = profile.iCfg.insulinEndTime / 3_600_000.0,
            basalHours = store.lastHours,
        )
    }

    /** The AIMI real ISF meter over the history, compared with the ISF of the profile in force (with its percentage). */
    private suspend fun observedIsf(steps: List<LearnerStep>, runs: List<ApsRun>): ObservedIsf? {
        val profile = profileFunction.getProfile() ?: return null
        val single = profileRepository.profiles.value.firstOrNull { it.name == profileFunction.getOriginalProfileName() } ?: return null
        val pct = (profileFunction.getRequestedProfile()?.percentage ?: 100).coerceAtLeast(1) / 100.0
        val basal = hourly(single.basal)
        return ObservedIsfEngine.card(
            steps = steps.takeLast(ObservedIsfEngine.DAYS * STEPS_PER_DAY),
            profileBasal = DoubleArray(24) { basal[it] * pct },
            profileIsfMgdl = profile.getIsfMgdl("Learner"),
            peakMin = profile.iCfg.insulinPeakTime / 60_000.0,
            diaH = profile.iCfg.insulinEndTime / 3_600_000.0,
            runs = runs,
        )
    }

    /**
     * The CR card over [steps]: the profile name, the card, and the profile CR per hour (at 100 %). Basal and CR of the
     * profile in force are used for all days (the CR the loop used = profile CR divided by the running percentage).
     */
    private suspend fun crCard(steps: List<LearnerStep>): Triple<String, CrCard, DoubleArray>? {
        val profile = profileFunction.getProfile() ?: return null
        val name = profileFunction.getOriginalProfileName()
        val single = profileRepository.profiles.value.firstOrNull { it.name == name } ?: return null
        val pct = (profileFunction.getRequestedProfile()?.percentage ?: 100).coerceAtLeast(1) / 100.0
        val basal = hourly(single.basal)
        val ic = hourly(single.ic)
        val card = CrCardEngine.card(steps, DoubleArray(24) { basal[it] * pct }, DoubleArray(24) { ic[it] / pct }, profile.getIsfMgdl("Learner"))
        return Triple(name, card, ic)
    }

    /**
     * "Перенести в профиль" under the hour table (user 12.12): the learned hours become a basal proposal, which the
     * user then puts into the profile with "Внести" (with its confirm dialog and the journal undo). Not while the live
     * AIMI basal learner is on (it already scales the basal: the change would count twice).
     */
    fun transferHours() {
        scope.launch {
            try {
                if (prefs.get(BooleanKey.LearnerAimiBasal)) return@launch finish(rh.gs(R.string.learner_why_basal_live))
                val name = profileFunction.getOriginalProfileName()
                val recent = history.steps(dateUtil.now(), BasalCardEngine.LOW_DAYS)
                val changes = BasalCardEngine.transfer(store.lastHours) { h -> BasalCardEngine.lowsNear(recent, h) > BasalCardEngine.LOW_MAX }
                if (changes.isEmpty()) return@launch finish(rh.gs(R.string.learner_transfer_nothing))
                store.proposal = BasalProposal(name, dateUtil.now(), changes)
                store.duraProposal = null
                store.crProposal = null
                finish(rh.gs(R.string.learner_transfer_ready))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                aapsLogger.error(LTag.APS, "Learner: transfer of the hours failed", e)
                finish(rh.gs(R.string.learner_profile_invalid, e.message.orEmpty()))
            }
        }
    }

    /**
     * Writes the dynamic CR multipliers (`DynamicCr`) from the CR card. [ic] is the profile CR per hour at 100 %, and that
     * is the base the loop compares with (user 13.12): a switch percentage does not reset the multipliers, only a change
     * of the CR in the profile does.
     */
    private fun updateDynamicCr(card: CrCard, ic: DoubleArray, now: Long) {
        val base = ic.copyOf()
        val update = DynamicCrEngine.update(
            previous = DynamicCr.learned(prefs),
            groups = card.groups,
            baseCr = base,
            changedAt = store.crLiveChangedAt,
            now = now,
            allowStronger = prefs.get(BooleanKey.ApsAutoIsfDynamicCrStronger)
        )
        prefs.put(StringNonKey.LearnerCrLive, DynamicCr.encode(update.hourly))
        prefs.put(LongNonKey.LearnerCrLiveAt, now)
        if (update.moved) {
            store.crLiveChangedAt = now
            aapsLogger.debug(LTag.APS, "Learner: dynamic CR moved: ${DynamicCr.encode(update.hourly)}")
        }
    }

    /** Why each part of the day's dynamic CR multiplier stands where it is, from the last CR card. */
    private fun crLiveWhy(): Map<CrSlot, CrLiveWhy> {
        val card = cr ?: return emptyMap()
        val learned = DynamicCr.learned(prefs)
        val stronger = prefs.get(BooleanKey.ApsAutoIsfDynamicCrStronger)
        val now = dateUtil.now()
        return CrSlot.entries.associateWith { slot ->
            DynamicCrEngine.why(card.groups.firstOrNull { it.slot == slot }, stronger, learned?.multipliers?.get(slot.fromHour % 24) ?: 1.0, store.crLiveChangedAt, now)
        }
    }

    /** The screen's +/- for the highest AIMI basal multiplier: 0.1 a step, inside the key's 1.0-2.5. */
    fun changeAimiBasalMax(step: Double) {
        val key = DoubleKey.LearnerAimiBasalMax
        val value = Math.round((prefs.get(key) + step).coerceIn(key.min, key.max) * 10) / 10.0
        prefs.put(key, value)
        aimiBasal.refresh()
    }

    /** "Внести" for dura: the AutoISF weight gets the proposed value, if nobody changed it since the card. */
    fun acceptDura() {
        val p = store.duraProposal ?: return
        store.duraProposal = null
        if (abs(prefs.get(DoubleKey.ApsAutoIsfDuraWeight) - p.from) > 0.001) {
            refresh(rh.gs(R.string.learner_dura_changed))
            return
        }
        prefs.put(DoubleKey.ApsAutoIsfDuraWeight, p.to)
        store.lastAppliedAt = dateUtil.now()
        store.addJournal(JournalEntry(dateUtil.now(), JournalKind.DURA, p.from.toString(), p.to.toString()))
        note(rh.gs(R.string.learner_why_dura_applied, p.from, p.to), dateUtil.now(), NOTE_LONG_MS)
        aapsLogger.debug(LTag.APS, "Learner: dura ${p.from} -> ${p.to} applied")
        refresh(rh.gs(R.string.learner_dura_applied))
    }

    /**
     * The percentage card (a safety card, lab PCTCARD + PCTMAX_100): once a day from 06:00, over the last 3 days. Not
     * while a temporary profile runs (tried again on the next tick), not while another proposal waits, not within 2 days
     * of its own last change.
     */
    private suspend fun maybeRunPctCard(force: Boolean = false) {
        val now = dateUtil.now()
        val local = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault())
        if (!force && local.hour < CARD_HOUR) return
        val today = local.toLocalDate().toEpochDay()
        if (!force && store.lastPctDay == today) return
        if (LearnerMemory.specialNow(now, store.specialDays)) return
        val running = profileFunction.getRequestedProfile()
        if (running != null && running.duration > 0L) return
        store.lastPctDay = today
        if (store.proposal != null || store.duraProposal != null || store.pctProposal != null || store.crProposal != null) return
        if (now - store.lastPctAppliedAt < PCT_GAP_MS) return
        // One pause for all changes: no percentage card while another applied change is still judged.
        if (store.lastAppliedAt > 0 && now - store.lastAppliedAt < CHANGE_GAP_MS) return
        val nowPct = running?.percentage ?: 100
        val card = PctCardEngine.card(history.steps(now, PctCardEngine.DAYS), nowPct)
        store.lastPct = Triple(card.highPct, card.lowPct, card.hintUp)
        aapsLogger.debug(LTag.APS, "Learner: percentage card $card")
        when {
            card.to != null && failed(JournalKind.PCT, now) -> note(rh.gs(R.string.learner_why_failed_before), now, NOTE_LONG_MS)
            card.to != null -> {
                store.pctProposal = PctProposal(nowPct, card.to, now, card.highPct, card.lowPct)
                notificationManager.post(NotificationId.AUTOMATION_MESSAGE, rh.gs(R.string.learner_notice_pct), level = NotificationLevel.INFO)
                nsHints.send("proposal", rh.gs(R.string.learner_notice_pct))
            }
            card.hintUp     -> note(rh.gs(R.string.learner_why_pct_hint, card.highPct), now, NOTE_LONG_MS)
        }
        refresh()
    }

    /**
     * For the virtual bench (the app's device tests): the basal and dura card, or the percentage card, now - without
     * their clock gates (06:00, every 4 days, once a day). Not used by the app itself.
     */
    suspend fun runBasalCardNowForBench() = runCard(dateUtil.now())

    suspend fun runPctCardNowForBench() = maybeRunPctCard(force = true)

    /** "Внести" for the percentage: a permanent switch of the running profile to the new percentage, time shift kept. */
    fun acceptPct() {
        if (!applying.compareAndSet(false, true)) return
        setBusy(true)
        scope.launch {
            try {
                val p = store.pctProposal ?: return@launch finish("")
                val running = profileFunction.getRequestedProfile()
                if (running != null && running.duration > 0L) return@launch finish(rh.gs(R.string.learner_wait_temporary))
                if ((running?.percentage ?: 100) != p.from) {
                    store.pctProposal = null
                    return@launch finish(rh.gs(R.string.learner_pct_changed))
                }
                val profileStore = profileRepository.profile.value
                val iCfg = running?.iCfg ?: profileFunction.getProfile()?.iCfg
                val name = running?.profileName ?: profileFunction.getOriginalProfileName()
                val now = dateUtil.now()
                val switch = if (profileStore != null && iCfg != null) profileFunction.createProfileSwitch(
                    profileStore = profileStore, profileName = name, durationInMinutes = 0, percentage = p.to,
                    timeShiftInHours = ((running?.timeshift ?: 0L) / HOUR_MS).toInt(), timestamp = now,
                    action = Action.PROFILE_SWITCH, source = Sources.Aaps, note = rh.gs(R.string.learner_switch_note_pct),
                    listValues = emptyList(), iCfg = iCfg
                ) else null
                store.pctProposal = null
                if (switch != null) {
                    store.lastPctAppliedAt = now
                    store.addJournal(JournalEntry(now, JournalKind.PCT, p.from.toString(), p.to.toString(), name))
                    note(rh.gs(R.string.learner_why_pct_applied, p.from, p.to), now, NOTE_LONG_MS)
                }
                aapsLogger.debug(LTag.APS, "Learner: percentage ${p.from} -> ${p.to}, switch=${switch != null}")
                finish(rh.gs(if (switch != null) R.string.learner_pct_applied else R.string.learner_saved_no_switch))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                aapsLogger.error(LTag.APS, "Learner: applying the percentage failed", e)
                finish(rh.gs(R.string.learner_profile_invalid, e.message.orEmpty()))
            } finally {
                applying.set(false)
            }
        }
    }

    /** "Внести" for the CR card: the profile gets the new CR in the hours of that part of the day, as "Внести" for the basal does. */
    fun acceptCr() {
        if (!applying.compareAndSet(false, true)) return
        setBusy(true)
        scope.launch {
            try {
                applyCr()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                aapsLogger.error(LTag.APS, "Learner: applying the CR failed", e)
                finish(rh.gs(R.string.learner_profile_invalid, e.message.orEmpty()))
            } finally {
                applying.set(false)
            }
        }
    }

    private suspend fun applyCr() {
        val proposal = store.crProposal ?: return finish("")
        val running = profileFunction.getRequestedProfile()
        if (running != null && running.duration > 0L) return finish(rh.gs(R.string.learner_wait_temporary))
        val index = profileRepository.profiles.value.indexOfFirst { it.name == proposal.profileName }
        val single = profileRepository.profiles.value.getOrNull(index) ?: return finish(rh.gs(R.string.learner_profile_gone))
        val hours = hourly(single.ic)
        if (proposal.changes.any { abs(hours[it.hour] - it.from) > 0.005 }) {
            store.crProposal = null
            return finish(rh.gs(R.string.learner_profile_changed))
        }
        val edited = single.copy(ic = withHours(single.ic, proposal.changes.associate { it.hour to it.to }))
        val percentage = running?.percentage ?: 100
        val errors = profileRepository.validateStructured(edited) + profileRepository.validatePumpCompatibility(edited, percentage)
        if (errors.isNotEmpty()) return finish(rh.gs(R.string.learner_profile_invalid, errors.joinToString { it.toString() }))
        val saved = profileRepository.replace(index, edited)
        if (saved.isFailure) return finish(rh.gs(R.string.learner_profile_invalid, saved.exceptionOrNull()?.message.orEmpty()))
        val now = dateUtil.now()
        val profileStore = profileRepository.profile.value
        val iCfg = running?.iCfg ?: profileFunction.getProfile()?.iCfg
        val switch = if (profileStore != null && iCfg != null) profileFunction.createProfileSwitch(
            profileStore = profileStore, profileName = proposal.profileName, durationInMinutes = 0, percentage = percentage,
            timeShiftInHours = ((running?.timeshift ?: 0L) / HOUR_MS).toInt(), timestamp = now,
            action = Action.PROFILE_SWITCH, source = Sources.Aaps, note = rh.gs(R.string.learner_switch_note_cr),
            listValues = emptyList(), iCfg = iCfg
        ) else null
        store.crProposal = null
        store.lastAppliedAt = now
        store.addJournal(
            JournalEntry(
                now, JournalKind.CR, proposal.changes.joinToString(";") { "${it.hour}=${it.from}" },
                proposal.changes.joinToString(";") { "${it.hour}=${it.to}" }, proposal.profileName
            )
        )
        note(rh.gs(R.string.learner_why_cr_applied), now, NOTE_LONG_MS)
        aapsLogger.debug(LTag.APS, "Learner: CR proposal applied to ${proposal.profileName} at $percentage %, switch=${switch != null}")
        finish(rh.gs(if (switch != null) R.string.learner_applied else R.string.learner_saved_no_switch))
    }

    fun refuseCr() {
        store.crProposal = null
        loopNotes.clear(NOTE_SOURCE)
        refresh(rh.gs(R.string.learner_refused))
    }

    fun refusePct() {
        store.pctProposal = null
        loopNotes.clear(NOTE_SOURCE)
        refresh(rh.gs(R.string.learner_refused))
    }

    fun refuseDura() {
        store.duraProposal = null
        loopNotes.clear(NOTE_SOURCE)
        refresh(rh.gs(R.string.learner_refused))
    }

    /** "Отказаться": the proposal is dropped and not remembered. */
    fun refuse() {
        store.proposal = null
        loopNotes.clear(NOTE_SOURCE)
        refresh(rh.gs(R.string.learner_refused))
    }

    private fun setBusy(busy: Boolean) {
        _status.value = _status.value.copy(busy = busy)
    }

    private fun finish(message: String) {
        refresh(message)
    }

    /** A line for the "why" of the overview (one learner line at a time). */
    private fun note(text: String, now: Long, keepMs: Long) = loopNotes.put(LoopNote(NOTE_SOURCE, text, now, now + keepMs))

    /** The screen calls this when it opens, so switches changed in the settings show at once. */
    fun refreshStatus() = refresh()

    /** "Special day" for 24 h: no cards, and its glucose is left out of every card and report later. */
    fun startSpecial() {
        val now = dateUtil.now()
        store.specialDays = (store.specialDays.filter { now - it.second < SPECIAL_KEEP_MS } + (now to now + LearnerMemory.SPECIAL_MS))
        history.specialDays = store.specialDays
        refresh()
    }

    /** Ends a running special day now (the time so far stays left out). */
    fun endSpecial() {
        val now = dateUtil.now()
        store.specialDays = store.specialDays.map { if (now >= it.first && now < it.second) it.first to now else it }
        history.specialDays = store.specialDays
        refresh()
    }

    fun setNsHints(on: Boolean) {
        store.nsHintsOn = on
        refresh()
    }

    private fun failed(kind: JournalKind, now: Long) = LearnerMemory.failedRecently(now, kind.name, store.failedKinds)

    private fun refresh(message: String = "") {
        val last = store.lastCardAt
        // A proposal not answered by the next card is old: the numbers it was made from have moved on.
        val now = dateUtil.now()
        store.proposal?.let { if (now - it.madeAt > PROPOSAL_MAX_AGE_MS) store.proposal = null }
        store.duraProposal?.let { if (now - it.madeAt > PROPOSAL_MAX_AGE_MS) store.duraProposal = null }
        // A waiting proposal is always in the "why", also after a restart of the app.
        store.proposal?.let { note(rh.gs(R.string.learner_why_proposal, it.changes.size), it.madeAt, PROPOSAL_NOTE_MS) }
        store.duraProposal?.let { note(rh.gs(R.string.learner_why_dura_proposal, it.from, it.to), it.madeAt, PROPOSAL_NOTE_MS) }
        store.crProposal?.let { if (now - it.madeAt > PROPOSAL_MAX_AGE_MS) store.crProposal = null }
        store.crProposal?.let { note(rh.gs(R.string.learner_why_cr_proposal), it.madeAt, PROPOSAL_NOTE_MS) }
        store.pctProposal?.let { if (now - it.madeAt > PCT_MAX_AGE_MS) store.pctProposal = null }
        store.pctProposal?.let { note(rh.gs(R.string.learner_why_pct_proposal, it.from, it.to), it.madeAt, PROPOSAL_NOTE_MS) }
        _status.value = Status(
            lastCardAt = last,
            nextCardAt = nextCardAt(last),
            proposal = store.proposal,
            duraProposal = store.duraProposal,
            lastDura = store.lastDura,
            pctProposal = store.pctProposal,
            lastPct = store.lastPct,
            lastPeakDia = store.lastPeakDia,
            peakDiaLiveOn = prefs.get(BooleanKey.LearnerAimiPeakDia),
            peakDiaLive = store.peakDiaLive,
            hypos = hypos,
            dayScores = dayScores,
            observedIsf = observedIsf,
            realIsf = realIsf,
            autoIsfAdvice = autoIsfAdvice,
            hints = hints,
            highs = highs,
            cr = cr,
            crProposal = store.crProposal,
            crLive = DynamicCr.learned(prefs)?.let { h -> CrSlot.entries.associateWith { h.multipliers[it.fromHour % 24] } },
            crLiveWhy = crLiveWhy(),
            crLiveOn = prefs.get(BooleanKey.ApsAutoIsfDynamicCr),
            ours = listOf(
                OurSwitch(R.string.learner_our_calm_low, prefs.get(BooleanKey.ApsAutoIsfCalmAfterLow)),
                OurSwitch(R.string.learner_our_calm_meal, prefs.get(BooleanKey.ApsAutoIsfCalmAfterMeal)),
                OurSwitch(R.string.learner_our_stacking, prefs.get(BooleanKey.ApsAutoIsfStackingBrake)),
                OurSwitch(R.string.learner_our_basal_stop, prefs.get(BooleanKey.ApsAutoIsfBasalStackCap)),
                OurSwitch(R.string.learner_our_soft_delta, prefs.get(BooleanKey.ApsAutoIsfSoftMaxDelta)),
                OurSwitch(R.string.learner_our_ngr, prefs.get(BooleanKey.ApsAutoIsfNightGrowth)),
                OurSwitch(R.string.learner_our_dyn_cr, prefs.get(BooleanKey.ApsAutoIsfDynamicCr)),
                OurSwitch(R.string.learner_our_dyn_cr_stronger, prefs.get(BooleanKey.ApsAutoIsfDynamicCrStronger)),
                OurSwitch(R.string.learner_our_aimi_basal, prefs.get(BooleanKey.LearnerAimiBasal)),
                OurSwitch(R.string.learner_our_peak_dia, prefs.get(BooleanKey.LearnerAimiPeakDia)),
                OurSwitch(R.string.learner_our_auditor, prefs.get(BooleanKey.AimiAuditorEnabled)),
            ),
            guards = guards,
            conflicts = conflicts,
            prediction = prediction,
            delivery = delivery,
            audit = audit,
            journal = store.journal,
            dura = prefs.get(DoubleKey.ApsAutoIsfDuraWeight),
            hours = store.lastHours,
            message = message,
            busy = false,
            specialUntil = store.specialDays.firstOrNull { now >= it.first && now < it.second }?.second,
            failedKinds = store.failedKinds.filterValues { now - it < LearnerMemory.FAILED_MS },
            weekly = weekly,
            night = night,
            nsHintsOn = store.nsHintsOn,
        )
    }

    private fun nextCardAt(last: Long): Long {
        val zone = ZoneId.systemDefault()
        val from = if (last > 0) last + CARD_EVERY_MS - 2 * 3_600_000L else dateUtil.now()
        var t = Instant.ofEpochMilli(from).atZone(zone).withHour(CARD_HOUR).withMinute(0).withSecond(0).withNano(0)
        if (t.toInstant().toEpochMilli() < from) t = t.plusDays(1)
        return t.toInstant().toEpochMilli()
    }

    /** The profile basal per hour (the value at the start of each hour). */
    private fun hourly(blocks: List<Block>): DoubleArray {
        val out = DoubleArray(24)
        for (h in 0 until 24) {
            var t = 0L
            var v = blocks.firstOrNull()?.amount ?: 0.0
            for (b in blocks) {
                if (h * HOUR_MS < t + b.duration) { v = b.amount; break }
                t += b.duration
            }
            out[h] = v
        }
        return out
    }

    private companion object {

        const val SPECIAL_KEEP_MS = 60L * 86_400_000L
        const val CARD_HOUR = 6
        const val CARD_EVERY_MS = 4 * 86_400_000L
        const val HOUR_MS = 3_600_000L
        const val TICK_MS = 10 * 60_000L
        const val STEPS_PER_DAY = 288
        const val NOTE_SOURCE = "learner"
        const val NOTE_SHORT_MS = 12 * 3_600_000L
        const val NOTE_LONG_MS = 24 * 3_600_000L
        const val PROPOSAL_NOTE_MS = 7 * 86_400_000L
        const val PROPOSAL_MAX_AGE_MS = CARD_EVERY_MS
        const val PCT_GAP_MS = 2 * 86_400_000L

        /** The pause after any applied change before a card of another kind may propose (user 12.12: 3 days). */
        const val CHANGE_GAP_MS = 3 * 86_400_000L
        const val REPORT_EVERY_MS = 3_600_000L
        const val DYNAMIC_CR_EVERY_MS = 6 * 3_600_000L
        const val PCT_MAX_AGE_MS = 2 * 86_400_000L
    }
}

private const val LEARNER_HOUR_MS = 3_600_000L

/**
 * [blocks] with the whole hours of [newByHour] set to their new value. Blocks shorter than an hour in the other
 * hours stay as they are (the profile is not flattened to hours); equal neighbours are joined.
 */
internal fun withHours(blocks: List<Block>, newByHour: Map<Int, Double>): List<Block> {
    val pieces = ArrayList<Block>()
    var t = 0L
    for (b in blocks) {
        var from = t
        val end = t + b.duration
        while (from < end) {
            val hourEnd = (from / LEARNER_HOUR_MS + 1) * LEARNER_HOUR_MS
            val to = minOf(end, hourEnd)
            pieces += Block(to - from, newByHour[(from / LEARNER_HOUR_MS).toInt()] ?: b.amount)
            from = to
        }
        t = end
    }
    val out = ArrayList<Block>()
    for (p in pieces) {
        val last = out.lastOrNull()
        if (last != null && abs(last.amount - p.amount) < 1e-9) out[out.size - 1] = Block(last.duration + p.duration, last.amount)
        else out += p
    }
    return out
}
