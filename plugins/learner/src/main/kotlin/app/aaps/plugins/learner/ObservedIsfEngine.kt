package app.aaps.plugins.learner

import app.aaps.plugins.learner.aimi.ObservedSensitivityMeter
import app.aaps.plugins.learner.pkpd.ExponentialKernel
import app.aaps.plugins.learner.pkpd.PkPdParams
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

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
    /** Self-check (user 12.12): confidence, check on the newer falls, drift, profile history. */
    val check: LearnCheck = LearnCheck(),
    /** Falls left out because the loop used another ISF than the profile then (AutoISF or autosens changed it). */
    val excludedAutoIsf: Int = 0,
    /** Median of real ISF / ISF of the profile in effect then; x [profileMgdl] = the real ISF for today's profile. */
    val ratio: Double? = null,
)

/** One clean fall: when, the real ISF, the profile ISF in effect then, the insulin it used up and the drop. */
data class IsfWindow(val startMs: Long, val isfMgdl: Double, val usedMgdl: Double, val absorbedU: Double, val dropMgdl: Double, val night: Boolean) {

    val ratio: Double get() = isfMgdl / usedMgdl
}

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

    /** A loop ISF more than this away from the profile ISF means AutoISF or autosens changed it: the fall is left out. */
    const val AUTOISF_TOLERANCE = 0.05
    const val MIN_WINDOWS = 3
    const val MIN_CHECK = 4
    private const val MIN_HIGH = 8

    /**
     * @param runs the loop runs of these days: a fall during which the loop used another ISF than the profile (AutoISF,
     * autosens) is left out, so the result is the ISF of the profile alone and not counted twice with AutoISF on top.
     */
    fun card(steps: List<LearnerStep>, profileBasal: DoubleArray, profileIsfMgdl: Double, peakMin: Double, diaH: Double, runs: List<ApsRun> = emptyList()): ObservedIsf {
        val meter = ObservedSensitivityMeter(windowRetentionMs = (DAYS + 1) * 24L * 3_600_000L, maxWindows = 2000)
        val kernel = ExponentialKernel()
        val curve = PkPdParams(diaHrs = diaH, peakMin = peakMin)
        val n = steps.size
        // The basal in effect then (profile history), today's profile only when not known.
        val netU = DoubleArray(n) { k -> steps[k].insulinU - (steps[k].profileBasalU ?: profileBasal[steps[k].hour]) * STEP_MIN / 60.0 }
        val closed = ArrayList<ObservedSensitivityMeter.Window>()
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
            )?.let { closed += it }
        }
        val end = steps.lastOrNull()?.time ?: 0L
        val from = end + 1 - (DAYS + 1) * 24L * 3_600_000L
        val first = steps.firstOrNull()?.time ?: 0L
        val sortedRuns = runs.sortedBy { it.time }
        var excluded = 0
        val kept = closed.filter { it.endMs > from && it.endMs <= end + 1 }.mapNotNull { w ->
            val k = ((w.startMs - first) / (STEP_MIN * 60_000L)).toInt().coerceIn(0, n - 1)
            val used = steps[k].isfMgdl?.takeIf { it > 0.0 } ?: profileIsfMgdl
            val changed = sortedRuns.any { run ->
                run.time >= w.startMs && run.time <= w.endMs &&
                    run.variableSensMgdl?.let { abs(it / used - 1.0) > AUTOISF_TOLERANCE } == true
            }
            if (changed) { excluded++; null }
            else IsfWindow(w.startMs, w.isfMgdlPerU, used, w.absorbedU, w.dropMgdl, w.stratum == ObservedSensitivityMeter.Stratum.NIGHT)
        }.sortedBy { it.startMs }
        val night = kept.filter { it.night }
        val day = kept.filter { !it.night }
        return ObservedIsf(
            medianMgdl = median(kept.map { it.isfMgdl }, MIN_WINDOWS), windows = kept.size,
            nightMedianMgdl = median(night.map { it.isfMgdl }, MIN_WINDOWS), nightWindows = night.size,
            dayMedianMgdl = median(day.map { it.isfMgdl }, MIN_WINDOWS), dayWindows = day.size,
            profileMgdl = profileIsfMgdl,
            check = check(kept),
            excludedAutoIsf = excluded,
            ratio = median(kept.map { it.ratio }, MIN_WINDOWS),
        )
    }

    /**
     * The same self-check as the CR card ([CrCardEngine.check]): the ISF learned from the older falls must predict the
     * drop of the newer ones better than the profile ISF did (errors in mg/dL); drift over 25 %; profile changed.
     */
    fun check(windows: List<IsfWindow>): LearnCheck {
        val profileChanged = windows.map { it.usedMgdl }.let { u -> u.isNotEmpty() && (u.max() - u.min()) > 0.05 * u.max() }
        if (windows.size < MIN_CHECK) return LearnCheck(profileChanged = profileChanged)
        val ratios = windows.map { it.ratio }
        val mean = ratios.average()
        val spread = if (mean > 0.0) sqrt(ratios.sumOf { (it - mean) * (it - mean) } / ratios.size) / mean else 1.0
        val older = windows.take(windows.size / 2)
        val newer = windows.drop(windows.size / 2)
        val learned = median(older.map { it.ratio }, 1) ?: 1.0
        val errUsed = newer.map { abs(it.absorbedU * it.usedMgdl - it.dropMgdl) }.average()
        val errLearned = newer.map { abs(it.absorbedU * it.usedMgdl * learned - it.dropMgdl) }.average()
        val all = median(ratios, 1) ?: 1.0
        val confirmed = (learned - 1.0) * (all - 1.0) > 0.0 && errLearned < errUsed * 0.95
        val newerRatio = median(newer.map { it.ratio }, 1) ?: learned
        val drift = learned > 0.0 && abs(newerRatio / learned - 1.0) > CrCardEngine.DRIFT
        val confidence = when {
            windows.size >= MIN_HIGH && spread < 0.25 && confirmed -> Confidence.HIGH
            spread < 0.40                                          -> Confidence.MEDIUM
            else                                                   -> Confidence.LOW
        }
        return LearnCheck(confidence, spread * 100.0, confirmed, errUsed, errLearned, drift, profileChanged)
    }

    private fun median(v: List<Double>, min: Int): Double? {
        if (v.size < min || v.isEmpty()) return null
        val s = v.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2.0
    }
}
