package app.aaps.plugins.learner

import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TE
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.aps.LoopNote
import app.aaps.core.interfaces.aps.LoopNotes
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationAction
import app.aaps.core.interfaces.notifications.NotificationHandle
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.pump.DetailedBolusInfo
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.BooleanNonKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.objects.runningMode.PumpCommandGate
import app.aaps.core.objects.runningMode.RunningModeGuard
import app.aaps.core.objects.wizard.DynamicCr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The split meal bolus on the learner screen (GIVES INSULIN, off by default, asks before it is turned on). The rule is
 * [SplitBolusEngine]; this class gives the doses through the command queue (all AAPS limits, the running mode checked)
 * and watches the rest every minute. The plan is removed from the store BEFORE the rest is sent, so it can never go twice.
 */
class SplitBolusRunner(
    private val store: LearnerStore,
    private val history: LearnerHistory,
    private val profileFunction: ProfileFunction,
    private val prefs: Preferences,
    private val dateUtil: DateUtil,
    private val loopNotes: LoopNotes,
    private val loop: Loop,
    private val commandQueue: CommandQueue,
    private val runningModeGuard: RunningModeGuard,
    private val notificationManager: NotificationManager,
    private val rh: ResourceHelper,
    private val aapsLogger: AAPSLogger,
    private val scope: CoroutineScope,
    private val nsHints: NsHints,
) {

    data class State(
        val on: Boolean = false,
        /** The fast rise rule is on. */
        val fastOn: Boolean = false,
        val preview: SplitPlan? = null,
        val plan: SplitPlan? = null,
        val message: String = "",
        val busy: Boolean = false,
        /** Why the rest still waits (null: nothing waits or not checked yet). */
        val waitReason: SplitWait? = null,
        /** The smoothed glucose when the preview was made, mg/dL (null: not known). */
        val previewBgMgdl: Double? = null,
        /** The last split meals with the glucose after them, newest first. */
        val report: List<SplitOutcome> = emptyList(),
        /** The first share proposals from the report (only shown). */
        val proposals: List<ShareProposal> = emptyList(),
    )

    private val _state = MutableStateFlow(State(on = store.splitOn, fastOn = store.splitFastOn, plan = store.splitPlan))
    val state: StateFlow<State> = _state.asStateFlow()
    private val giving = AtomicBoolean(false)
    private var job: Job? = null
    @Volatile private var warnHandle: NotificationHandle? = null

    /** After an app start: a rest that still waits is watched again. */
    fun start() {
        publish()
        if (store.splitPlan != null || fallWatchOpen(dateUtil.now())) watch()
        refreshReport()
    }

    fun stop() {
        job?.cancel()
        job = null
        prefs.put(BooleanNonKey.SplitMealAvailable, false)
    }

    /** The user's switch (the screen asks first). Off drops a waiting rest. */
    fun setFastOn(on: Boolean) {
        store.splitFastOn = on
        publish()
    }

    fun setOn(on: Boolean) {
        store.splitOn = on
        if (!on) {
            store.splitPlan?.let { endMeal(it.madeAt) { m -> m.copy(end = SplitEnd.CANCELLED) } }
            dropPlan()
        }
        publish()
    }

    /** The dose for [carbs] g of a [type] meal, shown to the family before anything is given. */
    fun preview(carbs: Double, type: MealType) {
        scope.launch {
            val now = dateUtil.now()
            val p = runCatching { planFor(carbs, type, now) }.getOrNull()
            val bg = runCatching { history.smoothedNow(now).first }.getOrNull()
            _state.value = _state.value.copy(preview = p, previewBgMgdl = bg, message = if (p == null) rh.gs(R.string.learner_split_no_profile) else "")
        }
    }

    /**
     * The meal dose: carbs / CR of now (the same CR as the bolus calculator, the learner's dynamic CR included when it
     * is on) minus the BOLUS insulin still active. The basal part of IOB is never added (see [SplitBolusEngine]).
     */
    private suspend fun planFor(carbs: Double, type: MealType, now: Long): SplitPlan? {
        val profile = profileFunction.getProfile() ?: return null
        val cr = profile.getIc() * DynamicCr.current(prefs, now)
        val total = SplitBolusEngine.dose(carbs, cr, history.bolusIob(), STEP)
        return SplitBolusEngine.plan(now, type, total, STEP).copy(carbsG = carbs)
    }

    /** "Give the first part": the carbs and the first part as one meal bolus; the rest waits. */
    fun startMeal() {
        val preview = _state.value.preview ?: return
        if (!store.splitOn || store.splitPlan != null) return
        if (!giving.compareAndSet(false, true)) return
        _state.value = _state.value.copy(busy = true)
        scope.launch {
            try {
                runningModeGuard.rejectionMessage(PumpCommandGate.CommandKind.BOLUS)?.let { return@launch done(it) }
                val now = dateUtil.now()
                // Calculated again now: the preview may be minutes old.
                val plan = planFor(preview.carbsG, preview.type, now) ?: return@launch done(rh.gs(R.string.learner_split_no_profile))
                val dbi = DetailedBolusInfo().apply {
                    insulin = plan.firstU
                    carbs = plan.carbsG
                    eventType = TE.Type.MEAL_BOLUS
                    timestamp = now
                    notes = rh.gs(R.string.learner_split_note_first)
                }
                val r = commandQueue.bolus(dbi)
                if (!r.success) return@launch done(rh.gs(R.string.learner_split_failed, r.comment))
                val waits = plan.restU >= SplitBolusEngine.MIN_BOLUS_U
                logMeal(SplitMeal(now, plan.type, plan.carbsG, plan.totalU, plan.firstU, end = if (waits) SplitEnd.WAITING else SplitEnd.FULL))
                if (waits) {
                    store.splitPlan = plan
                    note(rh.gs(R.string.learner_why_split_wait, plan.restU), now, SplitBolusEngine.SLOW_LIMIT_MS)
                }
                watch()
                aapsLogger.debug(LTag.APS, "Learner: split bolus started $plan")
                _state.value = _state.value.copy(preview = null)
                done(rh.gs(R.string.learner_split_started, plan.firstU, plan.restU))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                aapsLogger.error(LTag.APS, "Learner: split bolus failed", e)
                done(rh.gs(R.string.learner_split_failed, e.message.orEmpty()))
            } finally {
                giving.set(false)
            }
        }
    }

    /**
     * The bolus wizard gave the first part of a split meal ([firstU] of [totalU]). Only the rest is planned here, with
     * the same rules and limits as a meal started on the learner screen. Nothing happens when the split is off or a
     * rest already waits.
     */
    fun startFromWizard(madeAt: Long, type: MealType, totalU: Double, firstU: Double, carbsG: Double) {
        if (!store.splitOn || store.splitPlan != null || firstU <= 0.0 || totalU <= firstU) return
        val plan = SplitPlan(madeAt, type, totalU, firstU, carbsG)
        val waits = plan.restU >= SplitBolusEngine.MIN_BOLUS_U
        logMeal(SplitMeal(madeAt, plan.type, plan.carbsG, plan.totalU, plan.firstU, end = if (waits) SplitEnd.WAITING else SplitEnd.FULL))
        if (waits) {
            store.splitPlan = plan
            note(rh.gs(R.string.learner_why_split_wait, plan.restU), dateUtil.now(), SplitBolusEngine.SLOW_LIMIT_MS)
        }
        watch()
        aapsLogger.debug(LTag.APS, "Learner: split bolus from the wizard $plan")
        publish(rh.gs(R.string.learner_split_started, plan.firstU, plan.restU))
    }

    /** "Cancel the rest": nothing more is given for this meal. */
    fun cancel() {
        store.splitPlan?.let {
            endMeal(it.madeAt) { m -> m.copy(end = SplitEnd.CANCELLED) }
            scope.launch { nsHints.send("split", rh.gs(R.string.learner_split_cancelled), always = true) }
        }
        dropPlan()
        publish(rh.gs(R.string.learner_split_cancelled))
    }

    /** The waiting rest is gone; the watch goes on while the fall check of the last meal is open. */
    private fun dropPlan() {
        store.splitPlan = null
        prefs.put(BooleanNonKey.SplitMealAvailable, store.splitOn)
        dismissWarn()
        loopNotes.clear(NOTE_SOURCE)
        if (!fallWatchOpen(dateUtil.now())) {
            job?.cancel()
            job = null
        }
    }

    private fun dismissWarn() {
        warnHandle?.let { notificationManager.dismiss(it) }
        warnHandle = null
    }

    /** The last meal still needs the fall check: less than 3 hours old and no fall notice yet. */
    private fun fallWatchOpen(now: Long): Boolean =
        store.splitMeals.lastOrNull()?.let { it.fallWarnedAt == null && now - it.madeAt in 0..SplitBolusEngine.FALL_WATCH_MS } == true

    private fun logMeal(meal: SplitMeal) {
        store.splitMeals = SplitReport.upsert(store.splitMeals, meal, dateUtil.now())
    }

    private fun endMeal(madeAt: Long, change: (SplitMeal) -> SplitMeal) {
        store.splitMeals.firstOrNull { it.madeAt == madeAt }?.let { logMeal(change(it)) }
        refreshReport()
    }

    /** The report of the last meals and the share proposals (glucose from the database). */
    fun refreshReport() {
        scope.launch {
            runCatching {
                val now = dateUtil.now()
                val meals = store.splitMeals
                val glucose = if (meals.isEmpty()) emptyList() else history.glucoseBetween(meals.first().madeAt, now)
                val outcomes = meals.map { m -> SplitReport.outcome(m, glucose.filter { it.first in m.madeAt..m.madeAt + REPORT_WINDOW_MS }, now) }
                _state.value = _state.value.copy(
                    report = outcomes.reversed().take(REPORT_ROWS),
                    proposals = SplitReport.proposals(outcomes) { history.hourOf(it) }
                )
            }.onFailure { aapsLogger.error(LTag.APS, "Learner: split report failed", it) }
        }
    }

    private fun watch() {
        job?.cancel()
        job = scope.launch {
            while (isActive && (store.splitPlan != null || fallWatchOpen(dateUtil.now()))) {
                runCatching { check() }.onFailure { aapsLogger.error(LTag.APS, "Learner: split check failed", it) }
                delay(TICK_MS)
            }
        }
    }

    /** The loop's lowest prediction from a run of the last 15 minutes: eventual glucose and the insulin-only line. */
    private fun loopPrediction(now: Long): Double? {
        val request = loop.lastRun?.request ?: return null
        if (now - request.date > LOOP_MAX_AGE_MS) return null
        val eventual = runCatching { request.json()?.get("eventualBG")?.jsonPrimitive?.doubleOrNull }.getOrNull()
        val iobLine = runCatching {
            request.predictionsAsGv.filter { it.sourceSensor == SourceSensor.IOB_PREDICTION && it.timestamp <= now + PREDICTION_WINDOW_MS && it.value > 0 }
                .minOfOrNull { it.value }
        }.getOrNull()
        return listOfNotNull(eventual, iobLine).minOrNull()
    }

    /** Every minute while a rest waits or the last meal is in its fall check. */
    private suspend fun check() {
        val now = dateUtil.now()
        val (bg, delta15) = history.smoothedNow(now)
        if (checkFall(now, bg, delta15)) return
        val plan = store.splitPlan ?: return
        if (!store.splitOn) return cancel()
        val other = SplitBolusEngine.otherBoluses(history.bolusesSince(plan.madeAt - 60_000L, now), plan.madeAt, plan.firstU)
        val loopState = SplitLoopState(loopPrediction(now), history.lowInLast(now, AFTER_LOW_MINUTES))
        val fastOn = store.splitFastOn
        val steps5 = if (fastOn) history.smoothedSteps5(now) else null
        when (val d = SplitBolusEngine.decide(now, plan, bg, delta15, other, loopState, STEP, fastOn, steps5)) {
            // A notice made for the early half that runs past 20 min still gives only that half, and the plan stays.
            is SplitDecision.Give -> giveOrWarn(plan, d.units, now, early = plan.earlyU == 0.0 && plan.warnAt?.let { it - plan.madeAt < SplitBolusEngine.CHECK_FROM_MS } == true)
            is SplitDecision.GiveEarly -> giveOrWarn(plan, d.units, now, early = true)

            SplitDecision.Covered -> {
                endMeal(plan.madeAt) { it.copy(end = SplitEnd.COVERED) }
                dropPlan()
                publish(rh.gs(R.string.learner_split_covered))
            }

            SplitDecision.Dropped -> {
                endMeal(plan.madeAt) { it.copy(end = SplitEnd.DROPPED) }
                notificationManager.post(NotificationId.AUTOMATION_MESSAGE, rh.gs(R.string.learner_split_dropped), level = NotificationLevel.NORMAL)
                // Sent before dropPlan, which may stop the watch (this coroutine).
                nsHints.send("split", rh.gs(R.string.learner_split_dropped), always = true)
                dropPlan()
                publish(rh.gs(R.string.learner_split_dropped))
            }

            is SplitDecision.Wait -> {
                // Told "in 1 minute", but now it must wait: the notice goes away and comes again when the rest may go.
                if (plan.warnAt != null) {
                    store.splitPlan = plan.copy(warnAt = null, warnU = 0.0)
                    dismissWarn()
                }
                _state.value = _state.value.copy(plan = store.splitPlan, waitReason = d.why)
            }
        }
    }

    /**
     * Glucose under 4.5 and falling within 3 hours after the last meal: a waiting rest is cancelled and the family gets an
     * urgent notice that carbs may be needed. Once per meal. True when it fired.
     */
    private suspend fun checkFall(now: Long, bg: Double?, delta15: Double?): Boolean {
        val meal = store.splitMeals.lastOrNull() ?: return false
        if (meal.fallWarnedAt != null || !SplitBolusEngine.fallsAfterMeal(now, meal.madeAt, bg, delta15)) return false
        val waiting = store.splitPlan?.madeAt == meal.madeAt
        endMeal(meal.madeAt) { it.copy(fallWarnedAt = now, end = if (waiting) SplitEnd.FELL else it.end) }
        notificationManager.post(NotificationId.AUTOMATION_MESSAGE, rh.gs(R.string.learner_split_fall), level = NotificationLevel.URGENT)
        aapsLogger.debug(LTag.APS, "Learner: split meal, glucose falls after the meal, rest cancelled=$waiting")
        publish(rh.gs(R.string.learner_split_fall))
        // Sent before the watch may stop below (that cancels this coroutine).
        nsHints.send("split_fall", rh.gs(R.string.learner_split_fall), always = true)
        if (waiting) dropPlan() else if (!fallWatchOpen(now)) job?.cancel()
        return true
    }

    /** First a notice with a cancel button; the rest goes about a minute later if it still may go. Never more than told. */
    private suspend fun giveOrWarn(plan: SplitPlan, units: Double, now: Long, early: Boolean = false) {
        if (runningModeGuard.rejectionMessage(PumpCommandGate.CommandKind.BOLUS) != null) return
        if (SplitBolusEngine.mustWarn(plan, now)) {
            store.splitPlan = plan.copy(warnAt = now, warnU = units)
            dismissWarn()
            warnHandle = notificationManager.post(
                NotificationId.AUTOMATION_MESSAGE, rh.gs(R.string.learner_split_warn, units), level = NotificationLevel.IMPORTANT,
                actions = listOf(NotificationAction(TextRef.AndroidRes(R.string.learner_split_cancel)) { cancel() })
            )
            publish(rh.gs(R.string.learner_split_warn, units))
            nsHints.send("split", rh.gs(R.string.learner_split_warn, units), always = true)
            return
        }
        if (!SplitBolusEngine.readyToGive(plan, now)) return
        val give = minOf(units, plan.warnU)
        // The early part keeps the plan (the usual rule may give the remainder later); the usual rest ends it.
        store.splitPlan = if (early) plan.copy(warnAt = null, warnU = 0.0, earlyU = give) else null
        dismissWarn()
        val dbi = DetailedBolusInfo().apply {
            insulin = give
            eventType = TE.Type.MEAL_BOLUS
            timestamp = now
            notes = rh.gs(R.string.learner_split_note_rest)
        }
        val r = commandQueue.bolus(dbi)
        loopNotes.clear(NOTE_SOURCE)
        if (r.success) {
            loopNotes.put(LoopNote(NOTE_SOURCE, rh.gs(R.string.learner_why_split_given, give), now, now + NOTE_SHORT_MS))
            endMeal(plan.madeAt) { it.copy(end = if (early) it.end else SplitEnd.GIVEN, restU = it.restU + give, restAt = now) }
            nsHints.send("split", rh.gs(R.string.learner_split_rest_given, give), always = true)
        } else {
            notificationManager.post(NotificationId.AUTOMATION_MESSAGE, rh.gs(R.string.learner_split_failed, r.comment), level = NotificationLevel.URGENT)
            // A failed bolus ends the meal, also an early one: nothing more is given by itself.
            store.splitPlan = null
            endMeal(plan.madeAt) { it.copy(end = SplitEnd.DROPPED) }
        }
        aapsLogger.debug(LTag.APS, "Learner: split rest $give U, success=${r.success}")
        publish(if (r.success) rh.gs(R.string.learner_split_rest_given, give) else rh.gs(R.string.learner_split_failed, r.comment))
    }

    private fun done(message: String) {
        _state.value = _state.value.copy(busy = false)
        publish(message)
    }

    private fun publish(message: String = _state.value.message) {
        // The split box in the bolus wizard is shown only while a new split meal may start.
        prefs.put(BooleanNonKey.SplitMealAvailable, store.splitOn && store.splitPlan == null)
        _state.value = _state.value.copy(on = store.splitOn, fastOn = store.splitFastOn, plan = store.splitPlan, message = message, waitReason = if (store.splitPlan == null) null else _state.value.waitReason)
    }

    private fun note(text: String, now: Long, keepMs: Long) = loopNotes.put(LoopNote(NOTE_SOURCE, text, now, now + keepMs))

    companion object {

        const val NOTE_SOURCE = "learner_split"
        const val STEP = 0.05
        const val TICK_MS = 60_000L
        const val NOTE_SHORT_MS = 30 * 60_000L
        const val LOOP_MAX_AGE_MS = 15 * 60_000L
        const val PREDICTION_WINDOW_MS = 90 * 60_000L
        const val AFTER_LOW_MINUTES = 45
        const val REPORT_ROWS = 10
        const val REPORT_WINDOW_MS = 4 * 60 * 60_000L + 15 * 60_000L
    }
}
