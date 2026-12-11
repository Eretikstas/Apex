package app.aaps.plugins.learner

import app.aaps.plugins.learner.aimi.ObservedSensitivityMeter
import app.aaps.plugins.learner.pkpd.ExponentialKernel
import app.aaps.plugins.learner.pkpd.PkPdParams
import kotlin.math.max

/** The real ISF that the clean falls of the last days show, next to the ISF of the profile. Report only. */
data class ObservedIsf(
    /** Median over all windows, mg/dL per U, null below 3 windows. */
    val medianMgdl: Double?,
    val windows: Int,
    val nightMedianMgdl: Double?,
    val nightWindows: Int,
    val dayMedianMgdl: Double?,
    val dayWindows: Int,
    /** ISF of the profile in force, mg/dL per U. */
    val profileMgdl: Double,
)

/**
 * Our addition (docs/OUR_CHANGES.md): runs the AIMI `ObservedSensitivityMeter` (copied whole) over the learner history
 * instead of live in the loop.
 *
 * Every 5 minute step gives the meter: glucose, IOB (insulin above the profile basal, with the curve of the profile, as
 * AAPS counts it), carbs still absorbing (meal carbs over 3 h, hypo carbs over 1 h) and the insulin of the step above the
 * profile basal (as the SMB of the tick, so the meter credits it to the window).
 *
 * Difference from AIMI: there is no rate of glucose appearance in the history, so it is given as 0. Only declared carbs
 * (and 30 min before them) stop a window; a snack nobody entered can make the measured ISF too low.
 */
object ObservedIsfEngine {

    const val DAYS = 7

    private const val STEP_MIN = 5
    private const val MEAL_ABSORB_MIN = 180.0
    private const val HYPO_ABSORB_MIN = 60.0

    fun card(steps: List<LearnerStep>, profileBasal: DoubleArray, profileIsfMgdl: Double, peakMin: Double, diaH: Double): ObservedIsf {
        val meter = ObservedSensitivityMeter(windowRetentionMs = (DAYS + 1) * 24L * 3_600_000L, maxWindows = 2000)
        val kernel = ExponentialKernel()
        val curve = PkPdParams(diaHrs = diaH, peakMin = peakMin)
        val n = steps.size
        val netU = DoubleArray(n) { k -> steps[k].insulinU - profileBasal[steps[k].hour] * STEP_MIN / 60.0 }
        val tail = max(1, (diaH * 60.0 / STEP_MIN).toInt() + 1)
        val residual = DoubleArray(tail) { j -> kernel.iobResidual(j * STEP_MIN.toDouble(), curve) }
        for (k in 0 until n) {
            val s = steps[k]
            val bg = s.bgMgdl ?: continue
            var iob = 0.0
            // IOB before the insulin of this step: the meter adds that one itself (as the SMB of the tick).
            for (j in 1 until minOf(tail, k + 1)) iob += netU[k - j] * residual[j - 1]
            var carbs = 0.0
            for (j in 0 until minOf((MEAL_ABSORB_MIN / STEP_MIN).toInt(), k + 1)) {
                val past = steps[k - j]
                val m = j * STEP_MIN.toDouble()
                carbs += past.mealG * (1.0 - m / MEAL_ABSORB_MIN).coerceAtLeast(0.0)
                carbs += past.hypoG * (1.0 - m / HYPO_ABSORB_MIN).coerceAtLeast(0.0)
            }
            meter.observe(
                ObservedSensitivityMeter.Sample(
                    timestampMs = s.time,
                    localHourOfDay = s.hour,
                    bgMgdl = bg,
                    iobU = iob,
                    cobG = carbs,
                    smbU = netU[k],
                    deliveredBasalUph = 0.0,
                    profileBasalUph = 0.0,
                    raMgdlPerMin = 0.0,
                    lastBolusMs = 0L,
                )
            )
        }
        val end = steps.lastOrNull()?.time ?: 0L
        val r = meter.read(end + 1, (DAYS + 1) * 24L * 3_600_000L)
        return ObservedIsf(r.medianMgdlPerU, r.windowCount, r.nightMedianMgdlPerU, r.nightCount, r.dayMedianMgdlPerU, r.dayCount, profileIsfMgdl)
    }
}
