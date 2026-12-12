package app.aaps.plugins.learner

import app.aaps.plugins.learner.pkpd.AdaptivePkPdEstimator
import app.aaps.plugins.learner.pkpd.ExponentialKernel
import app.aaps.plugins.learner.pkpd.PkPdBounds
import app.aaps.plugins.learner.pkpd.PkPdLearningConfig
import app.aaps.plugins.learner.pkpd.PkPdParams
import app.aaps.plugins.learner.pkpd.PkpdLearningWindowGate
import kotlin.math.abs
import kotlin.math.max

/** The state of the live peak / DIA learner, see `LearnerStore.peakDiaLive`. */
data class PeakDiaLive(
    val peakMin: Double,
    val diaH: Double,
    val anchorPeakMin: Double,
    val anchorDiaH: Double,
    val profilePeakMin: Double,
    val profileDiaH: Double,
    /** Local epoch day of the last run. */
    val day: Long,
    /** When it last wrote the curve into the profile, 0 = never. */
    val appliedAt: Long = 0L,
)

/** What the peak / DIA card learned, next to the values of the profile. Report only: it never changes anything. */
data class PeakDiaResult(
    val peakMin: Double,
    val diaH: Double,
    val profilePeakMin: Double,
    val profileDiaH: Double,
    /** Learning steps the estimator took. */
    val accepted: Long,
    /** 5 minute steps that passed the clean window gate. */
    val cleanSteps: Int,
    val totalSteps: Int,
) {

    /** True when the learned curve is far enough from the profile to be worth a look. */
    val worthALook: Boolean
        get() = accepted >= MIN_ACCEPTED && (abs(peakMin - profilePeakMin) >= PEAK_LOOK_MIN || abs(diaH - profileDiaH) >= DIA_LOOK_H)

    companion object {

        const val MIN_ACCEPTED = 30L
        const val PEAK_LOOK_MIN = 5.0
        const val DIA_LOOK_H = 0.5
    }
}

/**
 * The peak / DIA card: the AIMI online peak and DIA learner (`AdaptivePkPdEstimator`, copied whole into
 * `app.aaps.plugins.learner.pkpd`), run over the last days of history instead of live in the loop.
 *
 * Every 5 minutes of history gives the estimator what AIMI gives it live: glucose, its 5 minute change, the net IOB
 * (insulin above the profile basal, with the curve of the profile, as AAPS counts it), the carbs still absorbing and the
 * minutes since the last bolus. The AIMI clean window gate (`PkpdLearningWindowGate`) decides which steps may teach it,
 * as in AIMI with the gate armed. It starts at the profile curve and is pulled back to it (the anchor), at the AIMI
 * default pace (at most 2 h DIA and 20 min peak per day).
 *
 * Differences from AIMI: the ISF is the profile ISF (AIMI uses an ISF from the TDD); the carbs still absorbing are
 * estimated here (meal carbs over 3 h, hypo carbs over 1 h), AIMI reads the COB of the loop; there is no meal belief, so
 * only the declared meal and the detected rise block a step.
 */
object PeakDiaCardEngine {

    const val DAYS = 14

    /** Live mode writes the learned curve into the profile when it is this far from it. */
    const val LIVE_PEAK_STEP_MIN = 1.0
    const val LIVE_DIA_STEP_H = 0.1

    /** AIMI bounds (DIA 3-8 h, peak 30-180 min) inside the AAPS free peak insulin limits (DIA from 5 h, peak 35-120 min). */
    const val DIA_MIN_H = 5.0
    const val DIA_MAX_H = 8.0
    const val PEAK_MIN_MIN = 35.0
    const val PEAK_MAX_MIN = 120.0

    /** The insulin above the profile basal in one step that counts as a bolus or SMB. */
    private const val BOLUS_MIN_U = 0.05
    private const val MEAL_ABSORB_MIN = 180.0
    private const val HYPO_ABSORB_MIN = 60.0
    private const val HIGH_CARB_G = 30.0
    private const val STEP_MIN = 5

    fun card(
        steps: List<LearnerStep>,
        profileBasal: DoubleArray,
        isfMgdl: Double,
        profilePeakMin: Double,
        profileDiaH: Double,
        startPeakMin: Double = profilePeakMin,
        startDiaH: Double = profileDiaH,
        anchorPeakMin: Double = profilePeakMin,
        anchorDiaH: Double = profileDiaH,
    ): PeakDiaResult {
        // The IOB is counted with the curve of the profile (what AAPS counts); the estimator starts where it stopped
        // last time (live mode) and is pulled to its anchor (the curve the user had when live mode was turned on).
        val profile = PkPdParams(diaHrs = profileDiaH, peakMin = profilePeakMin)
        val bounds = PkPdBounds(diaMinH = DIA_MIN_H, diaMaxH = DIA_MAX_H, peakMinMin = PEAK_MIN_MIN, peakMinMax = PEAK_MAX_MIN, maxDiaChangePerDayH = 2.0, maxPeakChangePerDayMin = 20.0).normalized()
        val cfg = PkPdLearningConfig(bounds = bounds, anchorDiaHrs = anchorDiaH, anchorPeakMin = anchorPeakMin, isfMgdlPerU = isfMgdl)
        val estimator = AdaptivePkPdEstimator(ExponentialKernel(), cfg, PkPdParams(diaHrs = startDiaH, peakMin = startPeakMin))
        val gate = PkpdLearningWindowGate()
        val kernel = ExponentialKernel()
        val n = steps.size
        val netU = DoubleArray(n) { k -> steps[k].insulinU - profileBasal[steps[k].hour] * STEP_MIN / 60.0 }
        // Remaining part of a dose after j steps, with the curve of the profile (the IOB AAPS shows).
        val tail = max(1, (profileDiaH * 60.0 / STEP_MIN).toInt() + 1)
        val residual = DoubleArray(tail) { j -> kernel.iobResidual(j * STEP_MIN.toDouble(), profile) }
        var lastBolus = -1
        var lastMeal = -1
        var lastMealHigh = false
        var clean = 0
        for (k in 0 until n) {
            val s = steps[k]
            if (netU[k] >= BOLUS_MIN_U) lastBolus = k
            if (s.mealG > 0.0 || s.hypoG > 0.0) {
                lastMeal = k
                lastMealHigh = s.mealG >= HIGH_CARB_G
            }
            val bg = s.bgMgdl ?: continue
            val prev = steps.getOrNull(k - 1)?.bgMgdl ?: continue
            val delta = bg - prev
            val epochMin = s.time / 60_000L
            var iob = 0.0
            for (j in 0 until minOf(tail, k + 1)) iob += netU[k - j] * residual[j]
            var carbs = 0.0
            for (j in 0 until minOf((MEAL_ABSORB_MIN / STEP_MIN).toInt(), k + 1)) {
                val past = steps[k - j]
                val m = j * STEP_MIN.toDouble()
                carbs += past.mealG * (1.0 - m / MEAL_ABSORB_MIN).coerceAtLeast(0.0)
                carbs += past.hypoG * (1.0 - m / HYPO_ABSORB_MIN).coerceAtLeast(0.0)
            }
            val verdict = gate.evaluate(
                epochMin = epochMin,
                deltaMgDlPer5 = delta,
                mealConfidence = null,
                declaredMealAgeMin = if (lastMeal >= 0) (k - lastMeal).toLong() * STEP_MIN else null,
                declaredMealHighCarb = lastMealHigh,
            )
            gate.record(epochMin, delta, bg)
            if (!verdict.pass || lastBolus < 0) continue
            clean++
            // As AIMI: the minutes since the bolus are clamped into the learning window before the update.
            val window = ((k - lastBolus) * STEP_MIN).coerceIn(AdaptivePkPdEstimator.LEARNING_WINDOW_MIN_MIN, AdaptivePkPdEstimator.LEARNING_WINDOW_MAX_MIN)
            estimator.update(epochMin, bg, delta, iob, carbs, window, exerciseFlag = false)
        }
        val learned = estimator.params()
        return PeakDiaResult(
            peakMin = learned.peakMin.coerceIn(PEAK_MIN_MIN, PEAK_MAX_MIN),
            diaH = learned.diaHrs.coerceIn(DIA_MIN_H, DIA_MAX_H),
            profilePeakMin = profilePeakMin,
            profileDiaH = profileDiaH,
            accepted = estimator.statusSnapshot().acceptedUpdateCount,
            cleanSteps = clean,
            totalSteps = n,
        )
    }
}
