package app.aaps.plugins.learner

import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TE
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.aps.LoopNote
import app.aaps.core.interfaces.aps.LoopNotes
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.pump.DetailedBolusInfo
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.interfaces.Preferences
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
) {

    data class State(
        val on: Boolean = false,
        val preview: SplitPlan? = null,
        val plan: SplitPlan? = null,
        val message: String = "",
        val busy: Boolean = false,
        /** Why the rest still waits (null: nothing waits or not checked yet). */
        val waitReason: SplitWait? = null,
    )

    private val _state = MutableStateFlow(State(on = store.splitOn, plan = store.splitPlan))
    val state: StateFlow<State> = _state.asStateFlow()
    private val giving = AtomicBoolean(false)
    private var job: Job? = null

    /** After an app start: a rest that still waits is watched again. */
    fun start() {
        publish()
        if (store.splitPlan != null) watch()
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    /** The user's switch (the screen asks first). Off drops a waiting rest. */
    fun setOn(on: Boolean) {
        store.splitOn = on
        if (!on) dropPlan()
        publish()
    }

    /** The dose for [carbs] g of a [type] meal, shown to the family before anything is given. */
    fun preview(carbs: Double, type: MealType) {
        scope.launch {
            val p = runCatching { planFor(carbs, type, dateUtil.now()) }.getOrNull()
            _state.value = _state.value.copy(preview = p, message = if (p == null) rh.gs(R.string.learner_split_no_profile) else "")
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
                if (plan.restU >= SplitBolusEngine.MIN_BOLUS_U) {
                    store.splitPlan = plan
                    note(rh.gs(R.string.learner_why_split_wait, plan.restU), now, SplitBolusEngine.SLOW_LIMIT_MS)
                    watch()
                }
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

    /** "Cancel the rest": nothing more is given for this meal. */
    fun cancel() {
        dropPlan()
        publish(rh.gs(R.string.learner_split_cancelled))
    }

    private fun dropPlan() {
        store.splitPlan = null
        job?.cancel()
        loopNotes.clear(NOTE_SOURCE)
    }

    private fun watch() {
        job?.cancel()
        job = scope.launch {
            while (isActive && store.splitPlan != null) {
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

    /** Every minute while a rest waits. */
    private suspend fun check() {
        val plan = store.splitPlan ?: return
        if (!store.splitOn) return cancel()
        val now = dateUtil.now()
        val (bg, delta15) = history.smoothedNow(now)
        val other = SplitBolusEngine.otherBoluses(history.bolusesSince(plan.madeAt - 60_000L, now), plan.madeAt, plan.firstU)
        val loopState = SplitLoopState(loopPrediction(now), history.lowInLast(now, AFTER_LOW_MINUTES))
        when (val d = SplitBolusEngine.decide(now, plan, bg, delta15, other, loopState, STEP)) {
            is SplitDecision.Give -> {
                if (runningModeGuard.rejectionMessage(PumpCommandGate.CommandKind.BOLUS) != null) return
                store.splitPlan = null
                val dbi = DetailedBolusInfo().apply {
                    insulin = d.units
                    eventType = TE.Type.MEAL_BOLUS
                    timestamp = now
                    notes = rh.gs(R.string.learner_split_note_rest)
                }
                val r = commandQueue.bolus(dbi)
                loopNotes.clear(NOTE_SOURCE)
                if (r.success) loopNotes.put(LoopNote(NOTE_SOURCE, rh.gs(R.string.learner_why_split_given, d.units), now, now + NOTE_SHORT_MS))
                else notificationManager.post(NotificationId.AUTOMATION_MESSAGE, rh.gs(R.string.learner_split_failed, r.comment), level = NotificationLevel.URGENT)
                aapsLogger.debug(LTag.APS, "Learner: split rest ${d.units} U, success=${r.success}")
                publish(if (r.success) rh.gs(R.string.learner_split_rest_given, d.units) else rh.gs(R.string.learner_split_failed, r.comment))
            }

            SplitDecision.Covered -> {
                dropPlan()
                publish(rh.gs(R.string.learner_split_covered))
            }

            SplitDecision.Dropped -> {
                dropPlan()
                notificationManager.post(NotificationId.AUTOMATION_MESSAGE, rh.gs(R.string.learner_split_dropped), level = NotificationLevel.NORMAL)
                publish(rh.gs(R.string.learner_split_dropped))
            }

            is SplitDecision.Wait -> _state.value = _state.value.copy(plan = plan, waitReason = d.why)
        }
    }

    private fun done(message: String) {
        _state.value = _state.value.copy(busy = false)
        publish(message)
    }

    private fun publish(message: String = _state.value.message) {
        _state.value = _state.value.copy(on = store.splitOn, plan = store.splitPlan, message = message, waitReason = if (store.splitPlan == null) null else _state.value.waitReason)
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
    }
}
