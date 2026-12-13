package app.aaps.plugins.learner

import app.aaps.plugins.learner.pkpd.ExponentialKernel
import app.aaps.plugins.learner.pkpd.PkPdParams
import java.util.Arrays
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/** Part of the day for the real ISF card (local hours). */
enum class IsfPart(val fromHour: Int, val toHour: Int) {

    NIGHT(0, 6), MORNING(6, 11), DAY(11, 17), EVENING(17, 24);

    companion object {

        fun of(hour: Int): IsfPart = entries.first { hour >= it.fromHour && hour < it.toHour }
    }
}

/** The AutoISF factor that changed the ISF most during a fall; [NONE] when all were near 1. */
enum class IsfFactor { BG, ACCE, PP, DURA, NONE }

/** One loop run for the real ISF card: the ISF it used, its temp rate and the AutoISF factors (null when not known). */
data class IsfRun(
    val time: Long,
    val usedIsfMgdl: Double?,
    val rate: Double? = null,
    val bgIsf: Double? = null,
    val acceIsf: Double? = null,
    val ppIsf: Double? = null,
    val duraIsf: Double? = null,
)

/**
 * Drift of glucose in one part of the day when no insulin above the profile basal acts and no carbs are absorbing,
 * mg/dL per 5 minutes. [low]..[high] is the 90 % range of the median. [reliable]: enough steps and the range does not
 * cross 0. A rise means the profile basal is too low then (or the liver gives more), a fall that it is too high.
 */
data class IsfDrift(val part: IsfPart, val steps: Int, val mgdlPer5: Double?, val low: Double?, val high: Double?, val reliable: Boolean)

/** One clean fall after the drift was taken off. [ratio] = real ISF / ISF the loop used then. */
data class RealIsfFall(
    val start: Long,
    val minutes: Int,
    val dropMgdl: Double,
    val absorbedU: Double,
    val usedMgdl: Double,
    val realMgdl: Double,
    val part: IsfPart,
    val factor: IsfFactor?,
    val weight: Double,
) {

    val ratio: Double get() = realMgdl / usedMgdl
}

/** Weighted median ratio for a group of falls; [enough] when it has at least [RealIsfEngine.ENOUGH] falls and a small spread. */
data class IsfGroup(val falls: Int, val ratio: Double?, val spread: Double?, val enough: Boolean)

/**
 * The forward check: for each newer fall, the drop it should have had from the falls of the earlier weeks only.
 * Errors are medians in mg/dL. [trusted]: the ratio by part of day predicted better than AutoISF as it is.
 */
data class IsfForward(val checked: Int, val errAsIsMgdl: Double, val errRatioMgdl: Double, val errPartMgdl: Double, val trusted: Boolean)

/** How the drift of a part of the day and the basal card agree. */
enum class BasalVerdict { BOTH_MORE, BOTH_LESS, BOTH_OK, DISAGREE, DRIFT_ONLY, CARD_ONLY, NO_DATA }

/**
 * The drift of [part] as basal: [driftUph] units per hour more (+) or less (-) basal it would take to hold glucose flat
 * (drift / ISF of the profile), [driftPct] that in percent of the profile basal then. [cardPct]: the basal card's need
 * against the profile basal in these hours, percent (null: the card has no hours there).
 */
data class BasalAgree(val part: IsfPart, val driftUph: Double?, val driftPct: Double?, val cardPct: Double?, val verdict: BasalVerdict)

data class RealIsf(
    val days: Int,
    val drift: List<IsfDrift>,
    val falls: Int,
    val all: IsfGroup,
    val parts: Map<IsfPart, IsfGroup>,
    val factors: Map<IsfFactor, IsfGroup>,
    val forward: IsfForward?,
    /** The drift against the basal card, per part of the day (empty: no card yet). */
    val basal: List<BasalAgree> = emptyList(),
)

/**
 * Our addition (docs/OUR_CHANGES.md, user 13.12): the real ISF, measured more carefully than [ObservedIsfEngine].
 * Report only: nothing goes into the loop.
 *
 * 1. Drift: in quiet 15 min steps (no carbs, no insulin above the profile basal acting) glucose still moves. This is the
 *    basal / liver part; it is found per part of the day.
 * 2. Falls of glucose without carbs: the drift of that part of the day is taken off, the rest is the insulin. Real ISF =
 *    that drop / insulin used up in the fall (with the insulin curve). Each fall gets a weight: short drops and many temp
 *    changes count less (sensor noise, unclear insulin).
 * 3. The real ISF against the ISF the loop used (with AutoISF in it), grouped by the AutoISF factor that changed it most.
 * 4. Forward check: the ratio learned from the earlier weeks must predict the drops of the next weeks better than AutoISF
 *    as it is, before the card says it can be trusted.
 */
object RealIsfEngine {

    const val DAYS = 30

    private const val STEP_MIN = 5
    private const val STEP_MS = STEP_MIN * 60_000L

    /** A meal of at least this many grams blocks [MEAL_BLOCK_MIN], smaller carbs and hypo carbs [SMALL_BLOCK_MIN]. */
    private const val MEAL_G = 12.0
    private const val MEAL_BLOCK_MIN = 180
    private const val SMALL_BLOCK_MIN = 60

    /** A quiet step: the insulin above the profile basal would move glucose less than this, mg/dL per 5 min. */
    private const val QUIET_BGI = 1.0
    private const val QUIET_MIN_BG = 80.0
    const val MIN_DRIFT_STEPS = 30

    /** A fall: at least [FALL_MIN] minutes, [FALL_DROP] mg/dL down, [FALL_U] units used up; no step rises more than [FALL_STEP_RISE]. */
    private const val FALL_MIN = 20
    private const val FALL_DROP = 18.0
    private const val FALL_U = 0.4
    private const val FALL_STEP_RISE = 1.8

    /** Sensor noise at each end of a drop (mg/dL) and the error of the used-up insulin (part) for the weight. */
    private const val SENSOR_NOISE = 7.6
    private const val INSULIN_ERR = 0.2
    private const val TEMP_CHANGE_U = 0.2

    /** A basal difference over this percent counts as "more" or "less", as in the basal card. */
    private const val BASAL_SIDE_PCT = 10.0

    /** A factor whose log is under this is "near 1". */
    private const val FACTOR_NEAR_ONE = 0.05

    /** A group needs this many falls and a spread under [MAX_SPREAD] (quartile range / median). */
    const val ENOUGH = 10
    private const val MAX_SPREAD = 0.5

    /** The forward check needs this many earlier falls, and this many checked falls to say anything. */
    private const val FORWARD_MIN_PRIOR = 8
    const val FORWARD_MIN_CHECKED = 8
    private const val FORWARD_BETTER = 0.9

    /** And at least this much smaller in mg/dL (0.2 mmol/L): a gain inside the sensor noise is no gain. */
    private const val FORWARD_MIN_GAIN = 3.6
    private const val WEEK_MS = 7 * 86_400_000L

    fun card(
        steps: List<LearnerStep>, runs: List<IsfRun>, profileBasal: DoubleArray, profileIsfMgdl: Double, peakMin: Double, diaH: Double,
        basalHours: List<HourResult> = emptyList(),
    ): RealIsf {
        val n = steps.size
        val sortedRuns = runs.sortedBy { it.time }
        val runTimes = sortedRuns.map { it.time }.toLongArray()
        val absorbed = absorbed(steps, profileBasal, peakMin, diaH)
        val used = DoubleArray(n) { k -> usedIsf(steps[k], sortedRuns, runTimes) ?: profileIsfMgdl }
        val blocked = blocked(steps)
        val drift = drift(steps, absorbed, used, blocked)
        val driftOf = drift.associate { it.part to (it.mgdlPer5 ?: 0.0) }
        val falls = falls(steps, absorbed, used, blocked, driftOf, sortedRuns, runTimes)
        val parts = IsfPart.entries.associateWith { p -> group(falls.filter { it.part == p }) }
        val factors = IsfFactor.entries.associateWith { f -> group(falls.filter { it.factor == f }) }
        val basal = if (basalHours.isEmpty()) emptyList() else basalCheck(drift, basalHours, profileBasal, profileIsfMgdl)
        return RealIsf(DAYS, drift, falls.size, group(falls), parts, factors, forward(falls, driftOf), basal)
    }

    /**
     * The drift against the basal card. Both are about the same thing (the basal), found in two ways: the card from clean
     * hours far from meals, the drift from quiet 15 min steps. When both point the same way the change is more likely
     * real; when they point different ways nothing should be changed.
     */
    internal fun basalCheck(drift: List<IsfDrift>, hours: List<HourResult>, profileBasal: DoubleArray, isfMgdl: Double): List<BasalAgree> =
        IsfPart.entries.map { p ->
            val d = drift.first { it.part == p }
            val inPart = hours.filter { it.hour >= p.fromHour && it.hour < p.toHour }
            val basal = (p.fromHour until p.toHour).map { profileBasal[it] }.average()
            val known = inPart.filter { it.need != null && it.profile > 0.0 }
            val cardPct = if (known.isEmpty()) null else known.sumOf { (it.need!! - it.profile) } / known.sumOf { it.profile } * 100.0
            val uph = d.mgdlPer5?.let { it * 12.0 / isfMgdl }
            val driftPct = uph?.let { u -> if (basal > 0.0) u / basal * 100.0 else null }
            // The drift counts only when it is sure and bigger than 10 % of the basal, as the card's own +-10 % step.
            val driftSide = if (!d.reliable || driftPct == null) null else side(driftPct)
            val cardSide = cardPct?.let { side(it) }
            val verdict = when {
                driftSide == null && cardSide == null -> BasalVerdict.NO_DATA
                driftSide == null                     -> if (cardSide == 0) BasalVerdict.BOTH_OK else BasalVerdict.CARD_ONLY
                cardSide == null                      -> if (driftSide == 0) BasalVerdict.BOTH_OK else BasalVerdict.DRIFT_ONLY
                driftSide == cardSide                 -> when (driftSide) { 1 -> BasalVerdict.BOTH_MORE; -1 -> BasalVerdict.BOTH_LESS; else -> BasalVerdict.BOTH_OK }
                driftSide * cardSide < 0              -> BasalVerdict.DISAGREE
                driftSide == 0                        -> BasalVerdict.CARD_ONLY
                else                                  -> BasalVerdict.DRIFT_ONLY
            }
            BasalAgree(p, uph, driftPct, cardPct, verdict)
        }

    private fun side(pct: Double): Int = when {
        pct > BASAL_SIDE_PCT  -> 1
        pct < -BASAL_SIDE_PCT -> -1
        else                  -> 0
    }

    /** Insulin above the profile basal used up in each step, units, with the curve in effect at each dose. */
    internal fun absorbed(steps: List<LearnerStep>, profileBasal: DoubleArray, peakMin: Double, diaH: Double): DoubleArray {
        val n = steps.size
        val kernel = ExponentialKernel()
        val curves = HashMap<Pair<Double, Double>, DoubleArray>()
        val out = DoubleArray(n)
        for (k in 0 until n) {
            val s = steps[k]
            val net = s.insulinU - (s.profileBasalU ?: profileBasal[s.hour]) * STEP_MIN / 60.0
            if (net == 0.0) continue
            val key = (s.peakMin ?: peakMin) to (s.diaH ?: diaH)
            val res = curves.getOrPut(key) {
                val c = PkPdParams(diaHrs = key.second, peakMin = key.first)
                val t = max(1, (key.second * 60.0 / STEP_MIN).toInt() + 2)
                DoubleArray(t) { j -> kernel.iobResidual(j * STEP_MIN.toDouble(), c) }
            }
            for (j in 0 until res.size - 1) {
                val at = k + j
                if (at >= n) break
                out[at] += net * (res[j] - res[j + 1])
            }
        }
        return out
    }

    private fun usedIsf(step: LearnerStep, runs: List<IsfRun>, times: LongArray): Double? {
        val run = runAt(step.time, runs, times)
        return run?.usedIsfMgdl ?: step.isfMgdl?.takeIf { it > 0.0 }
    }

    /** The newest run in the 10 minutes up to the end of the step at [time]. */
    private fun runAt(time: Long, runs: List<IsfRun>, times: LongArray): IsfRun? {
        var i = Arrays.binarySearch(times, time + STEP_MS)
        if (i < 0) i = -i - 2
        val r = runs.getOrNull(i) ?: return null
        return r.takeIf { it.time > time - 2 * STEP_MS }
    }

    /** Steps with carbs still absorbing: a meal blocks 3 h after it, small or hypo carbs 1 h. */
    internal fun blocked(steps: List<LearnerStep>): BooleanArray {
        val n = steps.size
        val out = BooleanArray(n)
        for (k in 0 until n) {
            val s = steps[k]
            val g = s.mealG + s.hypoG
            if (g <= 0.0) continue
            val until = if (s.mealG >= MEAL_G) MEAL_BLOCK_MIN else SMALL_BLOCK_MIN
            for (j in 0..until / STEP_MIN) if (k + j < n) out[k + j] = true
        }
        return out
    }

    private fun drift(steps: List<LearnerStep>, absorbed: DoubleArray, used: DoubleArray, blocked: BooleanArray): List<IsfDrift> {
        val rates = IsfPart.entries.associateWith { ArrayList<Double>() }
        for (k in 3 until steps.size) {
            val bg = steps[k].bgMgdl ?: continue
            val bg0 = steps[k - 3].bgMgdl ?: continue
            if (steps[k].time - steps[k - 3].time != 3 * STEP_MS) continue
            if ((k - 3..k).any { blocked[it] }) continue
            val bgi = (k - 2..k).sumOf { absorbed[it] * used[it] } / 3.0
            if (abs(bgi) >= QUIET_BGI || bg < QUIET_MIN_BG) continue
            // The small insulin effect left is added back, so it does not read as a falling drift.
            rates.getValue(IsfPart.of(steps[k].hour)) += (bg - bg0) / 3.0 + bgi
        }
        return IsfPart.entries.map { p ->
            val v = rates.getValue(p).sorted()
            if (v.size < MIN_DRIFT_STEPS) IsfDrift(p, v.size, null, null, null, false)
            else {
                // 90 % range of the median by order statistics.
                val half = 1.645 * sqrt(v.size.toDouble()) / 2.0
                val lo = v[(v.size / 2.0 - half).toInt().coerceIn(0, v.size - 1)]
                val hi = v[(v.size / 2.0 + half).toInt().coerceIn(0, v.size - 1)]
                IsfDrift(p, v.size, median(v), lo, hi, lo > 0.0 || hi < 0.0)
            }
        }
    }

    private fun falls(
        steps: List<LearnerStep>, absorbed: DoubleArray, used: DoubleArray, blocked: BooleanArray,
        driftOf: Map<IsfPart, Double>, runs: List<IsfRun>, times: LongArray,
    ): List<RealIsfFall> {
        val out = ArrayList<RealIsfFall>()
        val n = steps.size
        var i = 0
        while (i < n - 1) {
            if (steps[i].bgMgdl == null) { i++; continue }
            var j = i
            while (j + 1 < n) {
                val a = steps[j].bgMgdl ?: break
                val b = steps[j + 1].bgMgdl ?: break
                if (steps[j + 1].time - steps[j].time != STEP_MS || b - a > FALL_STEP_RISE) break
                j++
            }
            if (j > i) {
                val top = (i..j).maxBy { steps[it].bgMgdl!! }
                val bottom = (top..j).minBy { steps[it].bgMgdl!! }
                fall(steps, top, bottom, absorbed, used, blocked, driftOf, runs, times)?.let { out += it }
                i = j
            } else i++
        }
        return out
    }

    private fun fall(
        steps: List<LearnerStep>, top: Int, bottom: Int, absorbed: DoubleArray, used: DoubleArray, blocked: BooleanArray,
        driftOf: Map<IsfPart, Double>, runs: List<IsfRun>, times: LongArray,
    ): RealIsfFall? {
        val minutes = (bottom - top) * STEP_MIN
        val drop = steps[top].bgMgdl!! - steps[bottom].bgMgdl!!
        if (minutes < FALL_MIN || drop < FALL_DROP) return null
        if ((top..bottom).any { blocked[it] }) return null
        val units = (top + 1..bottom).sumOf { absorbed[it] }
        if (units < FALL_U) return null
        val part = IsfPart.of(steps[top].hour)
        // A rising drift hid part of the insulin effect: add it back; a falling drift did part of the drop.
        val insulinDrop = drop + (driftOf[part] ?: 0.0) * (bottom - top)
        if (insulinDrop <= 0.0) return null
        val usedMgdl = median((top..bottom).map { used[it] })
        val inFall = runs.subList(lowerIndex(times, steps[top].time - 2 * 60_000L), lowerIndex(times, steps[bottom].time + 1))
        val rates = inFall.mapNotNull { it.rate }
        val tempChanges = rates.zipWithNext().count { (a, b) -> abs(a - b) >= TEMP_CHANGE_U }
        val err2 = (SENSOR_NOISE / insulinDrop).let { it * it } + INSULIN_ERR * INSULIN_ERR
        return RealIsfFall(
            start = steps[top].time, minutes = minutes, dropMgdl = drop, absorbedU = units, usedMgdl = usedMgdl,
            realMgdl = insulinDrop / units, part = part, factor = factor(inFall), weight = 1.0 / err2 / (1 + tempChanges),
        )
    }

    private fun lowerIndex(times: LongArray, t: Long): Int {
        val i = Arrays.binarySearch(times, t)
        return if (i < 0) -i - 1 else generateSequence(i) { it - 1 }.takeWhile { it >= 0 && times[it] == t }.last()
    }

    /** The factor that moved the ISF most in these runs (median of each), null when the runs have no factors. */
    internal fun factor(runs: List<IsfRun>): IsfFactor? {
        fun med(f: (IsfRun) -> Double?): Double? = runs.mapNotNull(f).filter { it > 0.0 }.takeIf { it.isNotEmpty() }?.let { median(it) }
        val all = mapOf(IsfFactor.BG to med { it.bgIsf }, IsfFactor.ACCE to med { it.acceIsf }, IsfFactor.PP to med { it.ppIsf }, IsfFactor.DURA to med { it.duraIsf })
            .mapNotNull { (k, v) -> v?.let { k to abs(ln(it)) } }
        if (all.isEmpty()) return null
        val top = all.maxBy { it.second }
        return if (top.second < FACTOR_NEAR_ONE) IsfFactor.NONE else top.first
    }

    internal fun group(falls: List<RealIsfFall>): IsfGroup {
        if (falls.isEmpty()) return IsfGroup(0, null, null, false)
        val ratio = weightedMedian(falls.map { it.ratio to it.weight })
        val r = falls.map { it.ratio }.sorted()
        val spread = if (ratio > 0.0) (quantile(r, 0.75) - quantile(r, 0.25)) / ratio else null
        return IsfGroup(falls.size, ratio, spread, falls.size >= ENOUGH && spread != null && spread < MAX_SPREAD)
    }

    /** Errors of the predicted drops of each week, using only the falls of the weeks before it. */
    internal fun forward(falls: List<RealIsfFall>, driftOf: Map<IsfPart, Double>): IsfForward? {
        val sorted = falls.sortedBy { it.start }
        val t0 = sorted.firstOrNull()?.start ?: return null
        val asIs = ArrayList<Double>()
        val byRatio = ArrayList<Double>()
        val byPart = ArrayList<Double>()
        for (f in sorted) {
            val week = (f.start - t0) / WEEK_MS
            val prior = sorted.filter { (it.start - t0) / WEEK_MS < week }
            if (prior.size < FORWARD_MIN_PRIOR) continue
            val r = weightedMedian(prior.map { it.ratio to it.weight })
            val same = prior.filter { it.part == f.part }
            val rp = if (same.isEmpty()) r else weightedMedian(same.map { it.ratio to it.weight })
            val insulin = f.absorbedU * f.usedMgdl
            val drift = -(driftOf[f.part] ?: 0.0) * f.minutes / STEP_MIN
            asIs += abs(f.dropMgdl - (insulin + drift))
            byRatio += abs(f.dropMgdl - (insulin * r + drift))
            byPart += abs(f.dropMgdl - (insulin * rp + drift))
        }
        if (asIs.isEmpty()) return null
        val a = median(asIs)
        val p = median(byPart)
        return IsfForward(asIs.size, a, median(byRatio), p, asIs.size >= FORWARD_MIN_CHECKED && p < a * FORWARD_BETTER && a - p >= FORWARD_MIN_GAIN)
    }

    private fun weightedMedian(v: List<Pair<Double, Double>>): Double {
        val s = v.sortedBy { it.first }
        val total = s.sumOf { it.second }
        var acc = 0.0
        for ((x, w) in s) {
            acc += w
            if (acc >= total / 2.0) return x
        }
        return s.last().first
    }

    private fun quantile(sorted: List<Double>, q: Double): Double = sorted[(q * sorted.size).toInt().coerceAtMost(sorted.size - 1)]

    private fun median(v: List<Double>): Double {
        val s = v.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2.0
    }
}
