package app.aaps.plugins.learner.aimi

import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.iob.GlucoseStatusProvider
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.stats.TddCalculator
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.DoubleNonKey
import app.aaps.core.keys.LongNonKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.learner.LearnerStringNonKey
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant
import java.time.ZoneId

/** What the screen shows of the live AIMI basal learner. */
data class AimiBasalStatus(
    val enabled: Boolean = false,
    val shortTerm: Double = 1.0,
    val mediumTerm: Double = 1.0,
    val longTerm: Double = 1.0,
    val combined: Double = 1.0,
    /** The multiplier AutoISF uses now: the combined one inside 0.70 and the user's highest, 1.0 when off. */
    val used: Double = 1.0,
    val max: Double = 1.2,
    val at: Long = 0L,
)

/**
 * Feeds the AIMI basal learner ([AimiBasalLearner]) every 5 minutes, the way AIMI feeds it from its loop, and writes its
 * multiplier where AutoISF reads it (`DoubleNonKey.LearnerAimiBasalMultiplier`, with the time in
 * `LongNonKey.LearnerAimiBasalAt`). Only while `BooleanKey.LearnerAimiBasal` is on.
 *
 * Inputs as in AIMI: glucose and its 5 minute change; TDD of 7 and 30 days; "fasting" = night (22-06 h) and no meal
 * (AIMI: no meal mode; here: no carbs in the last 3 h); a hypo = glucose under 70 mg/dL now or in the last 75 minutes;
 * a persistent high = the lowest glucose of the last 60 minutes over 180 mg/dL; each event at most once in 30 minutes.
 * Like AIMI, the multiplier is not used without a 7 day TDD.
 */
@SingleIn(AppScope::class)
@Inject
class AimiBasalRunner(
    private val prefs: Preferences,
    private val glucoseStatusProvider: GlucoseStatusProvider,
    private val tddCalculator: TddCalculator,
    private val persistenceLayer: PersistenceLayer,
    private val dateUtil: DateUtil,
    private val aapsLogger: AAPSLogger,
) {

    private var learner: AimiBasalLearner? = null
    private var lastHypoNotify = 0L
    private var lastHyperNotify = 0L
    private var tddAt = 0L
    private var tdd7 = 0.0
    private var tdd30 = 0.0
    private val _status = MutableStateFlow(AimiBasalStatus())
    val status: StateFlow<AimiBasalStatus> = _status.asStateFlow()

    private fun learner(): AimiBasalLearner =
        learner ?: AimiBasalLearner(prefs.get(LearnerStringNonKey.AimiBasalState)).also { learner = it }

    suspend fun tick() {
        val now = dateUtil.now()
        val l = learner()
        if (!prefs.get(BooleanKey.LearnerAimiBasal)) {
            publish(l, enabled = false, used = 1.0, at = prefs.get(LongNonKey.LearnerAimiBasalAt))
            return
        }
        val gs = glucoseStatusProvider.getGlucoseStatusData() ?: return
        if (now - gs.date > GLUCOSE_MAX_AGE_MS) return
        if (now - tddAt > TDD_EVERY_MS) {
            tdd7 = tddCalculator.averageTDD(tddCalculator.calculate(7, allowMissingDays = true))?.data?.totalAmount ?: 0.0
            tdd30 = tddCalculator.averageTDD(tddCalculator.calculate(30, allowMissingDays = true))?.data?.totalAmount ?: 0.0
            tddAt = now
        }
        val hour = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).hour
        val night = hour >= 22 || hour <= 6
        val recentCarbs = persistenceLayer.getCarbsFromTimeToTimeExpanded(now - NO_MEAL_MS, now, true).any { it.amount > 0.0 }
        l.process(now, gs.glucose, gs.delta, tdd7, tdd30, isFastingTime = night && !recentCarbs)

        val hypoFloor = persistenceLayer.getBgReadingsDataFromTimeToTime(now - HYPO_LOOKBACK_MS, now, true).minOfOrNull { it.value } ?: gs.glucose
        if ((hypoFloor < AimiBasalLearner.HYPO_MGDL || gs.glucose < AimiBasalLearner.HYPO_MGDL) && now - lastHypoNotify >= AimiBasalLearner.EVENT_GAP_MS) {
            lastHypoNotify = now
            l.onHypoDetected(now)
        }
        val hyperFloor = persistenceLayer.getBgReadingsDataFromTimeToTime(now - AimiBasalLearner.EVENT_LOOKBACK_MS, now, true).minOfOrNull { it.value } ?: gs.glucose
        if (gs.glucose > AimiBasalLearner.PERSISTENT_HYPER_MGDL && hyperFloor > AimiBasalLearner.PERSISTENT_HYPER_MGDL && now - lastHyperNotify >= AimiBasalLearner.EVENT_GAP_MS) {
            lastHyperNotify = now
            l.onPersistentHyper(now)
        }

        val multiplier = if (tdd7 > 0.0) l.getMultiplier() else 1.0
        prefs.put(LearnerStringNonKey.AimiBasalState, l.state())
        prefs.put(DoubleNonKey.LearnerAimiBasalMultiplier, multiplier)
        prefs.put(LongNonKey.LearnerAimiBasalAt, now)
        val used = multiplier.coerceIn(AimiBasalLearner.CLAMP_MIN, prefs.get(DoubleKey.LearnerAimiBasalMax).coerceAtLeast(1.0))
        aapsLogger.debug(LTag.APS, "Learner: AIMI basal S=${l.shortTermMultiplier} M=${l.mediumTermMultiplier} L=${l.longTermMultiplier} used=$used")
        publish(l, enabled = true, used = used, at = now)
    }

    /** The screen's switch. Turning it off makes AutoISF stop using the multiplier at once. */
    fun setEnabled(on: Boolean) {
        prefs.put(BooleanKey.LearnerAimiBasal, on)
        val l = learner()
        publish(l, enabled = on, used = if (on) _status.value.used else 1.0, at = prefs.get(LongNonKey.LearnerAimiBasalAt))
    }

    fun refresh() {
        val l = learner()
        val on = prefs.get(BooleanKey.LearnerAimiBasal)
        val at = prefs.get(LongNonKey.LearnerAimiBasalAt)
        val fresh = on && dateUtil.now() - at <= GLUCOSE_MAX_AGE_MS + TICK_MS
        val used = if (fresh) prefs.get(DoubleNonKey.LearnerAimiBasalMultiplier)
            .coerceIn(AimiBasalLearner.CLAMP_MIN, prefs.get(DoubleKey.LearnerAimiBasalMax).coerceAtLeast(1.0)) else 1.0
        publish(l, enabled = on, used = used, at = at)
    }

    private fun publish(l: AimiBasalLearner, enabled: Boolean, used: Double, at: Long) {
        _status.value = AimiBasalStatus(
            enabled = enabled, shortTerm = l.shortTermMultiplier, mediumTerm = l.mediumTermMultiplier, longTerm = l.longTermMultiplier,
            combined = l.getMultiplier(), used = used, max = prefs.get(DoubleKey.LearnerAimiBasalMax), at = at
        )
    }

    companion object {

        const val TICK_MS = 5 * 60_000L
        private const val GLUCOSE_MAX_AGE_MS = 10 * 60_000L
        private const val TDD_EVERY_MS = 60 * 60_000L
        private const val NO_MEAL_MS = 3 * 60 * 60_000L
        /** AIMI looks 75 minutes back for a hypo (`AUTODRIVE_POST_HYPO_MIN_BG_LOOKBACK_MINUTES`). */
        private const val HYPO_LOOKBACK_MS = 75 * 60_000L
    }
}
