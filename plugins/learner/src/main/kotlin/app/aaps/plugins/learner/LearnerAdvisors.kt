package app.aaps.plugins.learner

import app.aaps.core.data.model.TE
import app.aaps.core.interfaces.aps.LoopNote
import app.aaps.core.interfaces.aps.LoopNotes
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.utils.DateUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The learner's advisors (user 13.12): the low forecast, the meal at a low glucose, the hypo treatment size, the sensor
 * and the cannula hints. The rules are in `AdvisorEngines.kt`. Text only: a note in the overview "why" and, for the low
 * forecast and the meal at a low, a silent notice. No dose, value, alarm or loop setting is changed, and nothing is
 * written to Nightscout.
 */
class LearnerAdvisors(
    private val store: LearnerStore,
    private val history: LearnerHistory,
    private val loopNotes: LoopNotes,
    private val notificationManager: NotificationManager,
    private val dateUtil: DateUtil,
    private val rh: ResourceHelper,
    private val aapsLogger: AAPSLogger,
    private val scope: CoroutineScope,
    private val nsHints: NsHints,
) {

    data class State(
        val lowPredOn: Boolean = true,
        val lowMealOn: Boolean = true,
        val sensorOn: Boolean = true,
        val cannulaOn: Boolean = true,
        /** The low forecast's learned margin, mg/dL (0 = as built). */
        val lowPredMarginMgdl: Double = 0.0,
        /** Of the checked warnings: how many were followed by a real low, and how many were checked. */
        val lowPredTrue: Int = 0,
        val lowPredChecked: Int = 0,
        val lastWarningAt: Long? = null,
        val hypoSize: HypoSize? = null,
        val cannulaStats: CannulaStats? = null,
        val sensorHint: SensorHint? = null,
        val cannulaHint: CannulaHint? = null,
        val lowMeal: MealEntry? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private var job: Job? = null
    private var learnedAt = 0L
    private var lastLowMealAt = 0L

    fun start() {
        publish()
        job?.cancel()
        job = scope.launch {
            while (isActive) {
                try {
                    tick()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    aapsLogger.error(LTag.APS, "Learner: advisors failed", e)
                }
                delay(TICK_MS)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    fun setLowPred(on: Boolean) = switch { store.lowPredOn = on; if (!on) loopNotes.clear(PRED_NOTE) }
    fun setLowMeal(on: Boolean) = switch { store.lowMealOn = on; if (!on) loopNotes.clear(LOW_MEAL_NOTE) }
    fun setSensor(on: Boolean) = switch { store.sensorHintOn = on; if (!on) loopNotes.clear(SENSOR_NOTE) }
    fun setCannula(on: Boolean) = switch { store.cannulaHintOn = on; if (!on) loopNotes.clear(CANNULA_NOTE) }

    private fun switch(block: () -> Unit) {
        block()
        publish()
        scope.launch { runCatching { tick() }.onFailure { aapsLogger.error(LTag.APS, "Learner: advisors failed", it) } }
    }

    private suspend fun tick() {
        val now = dateUtil.now()
        if (now - learnedAt > LEARN_EVERY_MS) learn(now)
        checkLowPred(now)
        checkLowMeal(now)
        checkSensor(now)
        checkCannula(now)
        publish()
    }

    /** What is learned from the history: the hypo treatment size and the cannula statistics (30 days). */
    private suspend fun learn(now: Long) {
        val steps = history.steps(now, LEARN_DAYS)
        val size = HypoSizeEngine.learn(steps)
        val cannula = CannulaHintEngine.stats(steps)
        learnedAt = now
        _state.value = _state.value.copy(hypoSize = size, cannulaStats = cannula)
    }

    /** The low forecast: check old warnings, learn the margin, warn when the forecast is low. */
    private suspend fun checkLowPred(now: Long) {
        var warnings = store.lowWarnings
        if (warnings.any { it.trueLow == null && now - it.at >= LowPredictEngine.CHECK_MS }) {
            warnings = warnings.map { w ->
                if (w.trueLow == null && now - w.at >= LowPredictEngine.CHECK_MS)
                    w.copy(trueLow = history.lowBetween(w.at, w.at + LowPredictEngine.CHECK_MS, LowPredictEngine.LOW_MGDL))
                else w
            }
            store.lowWarnings = warnings
            store.lowPredMargin = LowPredictEngine.learn(store.lowPredMargin, warnings)
        }
        if (!store.lowPredOn) return
        val (bg, delta15) = history.smoothedNow(now)
        val last = warnings.lastOrNull()?.at ?: 0L
        if (!LowPredictEngine.warn(now, bg, delta15?.let { it / 3.0 }, store.lowPredMargin, last)) return
        store.lowWarnings = warnings + LowWarning(now)
        val grams = _state.value.hypoSize?.let { HypoSizeEngine.suggest(it, LowPredictEngine.LOW_MGDL) }
        val bgMmol = (bg ?: 0.0) / MGDL_PER_MMOL
        val text = if (grams != null) rh.gs(R.string.learner_low_pred_grams, bgMmol, grams) else rh.gs(R.string.learner_low_pred, bgMmol)
        loopNotes.put(LoopNote(PRED_NOTE, text, now, now + LowPredictEngine.GAP_MS))
        notificationManager.post(NotificationId.AUTOMATION_MESSAGE, text, level = NotificationLevel.IMPORTANT, validMinutes = 30)
        nsHints.send("low_pred", text, always = true)
        aapsLogger.debug(LTag.APS, "Learner: low forecast warning, margin ${store.lowPredMargin}")
    }

    /** A meal of 13 g or more logged at a glucose under 5.0: fast carbs first, the bolus smaller or later. */
    private suspend fun checkLowMeal(now: Long) {
        if (!store.lowMealOn) return
        val meal = LowMealHintEngine.check(now, history.recentCarbs(now))
        _state.value = _state.value.copy(lowMeal = meal)
        if (meal == null || meal.time == lastLowMealAt) return
        lastLowMealAt = meal.time
        val text = rh.gs(R.string.learner_why_low_meal, (meal.bgMgdl ?: 0.0) / MGDL_PER_MMOL)
        loopNotes.put(LoopNote(LOW_MEAL_NOTE, text, meal.time, meal.time + LowMealHintEngine.SHOW_MS))
        notificationManager.post(NotificationId.AUTOMATION_MESSAGE, text, level = NotificationLevel.IMPORTANT, validMinutes = 30)
        nsHints.send("low_meal_${meal.time}", text)
    }

    private suspend fun checkSensor(now: Long) {
        if (!store.sensorHintOn) return
        val changeAt = history.lastEvent(now, TE.Type.SENSOR_CHANGE)
        val readings = changeAt?.let { history.glucoseBetween(it - 10 * 60_000L, now) }.orEmpty()
        val hint = SensorHintEngine.check(now, changeAt, readings)
        _state.value = _state.value.copy(sensorHint = hint)
        if (hint == null) return loopNotes.clear(SENSOR_NOTE)
        val text = when (hint.kind) {
            SensorHintKind.FIRST_HOURS -> rh.gs(R.string.learner_why_sensor_first_hours)
            SensorHintKind.JUMP        -> rh.gs(R.string.learner_why_sensor_jump, (hint.fromMgdl ?: 0.0) / MGDL_PER_MMOL, (hint.toMgdl ?: 0.0) / MGDL_PER_MMOL)
        }
        val until = if (hint.kind == SensorHintKind.FIRST_HOURS) hint.changeAt + SensorHintEngine.FIRST_HOURS_MS else hint.at + SensorHintEngine.JUMP_SHOW_MS
        loopNotes.put(LoopNote(SENSOR_NOTE, text, if (hint.kind == SensorHintKind.JUMP) hint.at else hint.changeAt, until))
        nsHints.send(if (hint.kind == SensorHintKind.JUMP) "sensor_jump_${hint.at}" else "sensor_${hint.changeAt}", text)
    }

    private suspend fun checkCannula(now: Long) {
        if (!store.cannulaHintOn) return
        val changeAt = history.lastEvent(now, TE.Type.CANNULA_CHANGE)
        val minAge = _state.value.cannulaStats?.hintFromH ?: CannulaHintEngine.DEFAULT_AGE_H
        val readings = if (changeAt == null) emptyList() else history.glucoseBetween(now - CannulaHintEngine.WINDOW_MS, now)
        val hint = CannulaHintEngine.check(now, changeAt, readings, minAge)
        _state.value = _state.value.copy(cannulaHint = hint)
        if (hint == null) return loopNotes.clear(CANNULA_NOTE)
        loopNotes.put(LoopNote(CANNULA_NOTE, rh.gs(R.string.learner_why_cannula, hint.ageH, hint.highPct), now, now + 2 * TICK_MS))
        nsHints.send("cannula_$changeAt", rh.gs(R.string.learner_why_cannula, hint.ageH, hint.highPct))
    }

    private fun publish() {
        val checked = store.lowWarnings.filter { it.trueLow != null }
        _state.value = _state.value.copy(
            lowPredOn = store.lowPredOn, lowMealOn = store.lowMealOn, sensorOn = store.sensorHintOn, cannulaOn = store.cannulaHintOn,
            lowPredMarginMgdl = store.lowPredMargin, lowPredTrue = checked.count { it.trueLow == true }, lowPredChecked = checked.size,
            lastWarningAt = store.lowWarnings.lastOrNull()?.at,
            sensorHint = if (store.sensorHintOn) _state.value.sensorHint else null,
            cannulaHint = if (store.cannulaHintOn) _state.value.cannulaHint else null,
            lowMeal = if (store.lowMealOn) _state.value.lowMeal else null,
        )
    }

    companion object {

        const val TICK_MS = 5 * 60_000L
        const val LEARN_EVERY_MS = 6 * 3_600_000L
        const val LEARN_DAYS = 30
        const val MGDL_PER_MMOL = 18.016
        const val PRED_NOTE = "learner_low_pred"
        const val LOW_MEAL_NOTE = "learner_low_meal"
        const val SENSOR_NOTE = "learner_sensor"
        const val CANNULA_NOTE = "learner_cannula"
    }
}
