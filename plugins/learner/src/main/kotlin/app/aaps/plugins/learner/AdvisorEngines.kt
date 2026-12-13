package app.aaps.plugins.learner

import kotlin.math.abs
import kotlin.math.ceil

/*
 * The learner's advisors (user 13.12, ported from the `learner-all` branch). All of them only show text: a note in the
 * overview "why" and a notice. None of them changes a dose, a value, an alarm or the loop.
 */

/** One low warning given: when, and whether a low (under 3.9) really came within [LowPredictEngine.CHECK_MS] after it. */
data class LowWarning(val at: Long, val trueLow: Boolean? = null)

/**
 * The learner's low forecast. It looks ~30 minutes ahead and LEARNS to give fewer false warnings, never to give fewer
 * true ones on its own.
 *
 * - Forecast: smoothed glucose now + 6 x its change per 5 minutes (averaged over 15 min) = glucose in 30 min.
 * - Warning when the forecast is under 3.9 - margin and the glucose now is under 6.5 mmol/L and falling; at most one
 *   warning per [GAP_MS] (30 min).
 * - Every warning is checked 40 min later: did a low come (true) or not (false)?
 * - Learning, from the last [WINDOW] checked warnings (at least 5): more than half false -> the margin one step stricter
 *   (+0.5 mmol/L, at most 1.5); four of five true or more -> one step looser (not under 0). So it warns less often only
 *   when it was wrong often.
 */
object LowPredictEngine {

    const val LOW_MGDL = 70.0
    const val NOW_MAX_MGDL = 117.0
    const val AHEAD_STEPS = 6
    const val GAP_MS = 30 * 60_000L
    const val CHECK_MS = 40 * 60_000L
    const val WINDOW = 10
    const val STEP_MGDL = 9.0
    const val MAX_MARGIN = 27.0
    const val KEEP = 40

    fun forecast(bgMgdl: Double, delta5Mgdl: Double): Double = bgMgdl + AHEAD_STEPS * delta5Mgdl

    /** Whether to warn now. [lastWarning] is the time of the last warning (0 = none). */
    fun warn(now: Long, bgMgdl: Double?, delta5Mgdl: Double?, margin: Double, lastWarning: Long): Boolean {
        if (bgMgdl == null || delta5Mgdl == null || now - lastWarning < GAP_MS) return false
        return bgMgdl < NOW_MAX_MGDL && delta5Mgdl < 0.0 && forecast(bgMgdl, delta5Mgdl) < LOW_MGDL - margin
    }

    /** The new margin from the checked warnings (newest last). */
    fun learn(margin: Double, checked: List<LowWarning>): Double {
        val last = checked.filter { it.trueLow != null }.takeLast(WINDOW)
        if (last.size < 5) return margin
        val trueShare = last.count { it.trueLow == true }.toDouble() / last.size
        return when {
            trueShare < 0.5  -> (margin + STEP_MGDL).coerceAtMost(MAX_MARGIN)
            trueShare >= 0.8 -> (margin - STEP_MGDL).coerceAtLeast(0.0)
            else             -> margin
        }
    }
}

/** A carb entry for the low meal hint: time, grams, and the sensor glucose at that time in mg/dL (null when not known). */
data class MealEntry(val time: Long, val grams: Double, val bgMgdl: Double?)

/**
 * The "meal at a low glucose" hint. A meal eaten at a low glucose often ends in a low anyway, with or without a bolus:
 * the food lifts too slowly. So the hint says: fast carbs first, the meal bolus smaller or later.
 *
 * - A carb entry of [MIN_MEAL_G] g or more in the last [SHOW_MS] (30 min) at a glucose under [LOW_MGDL] (5.0 mmol/L,
 *   user 13.12; the old branch used 4.5).
 * - The newest such meal is returned; the hint is shown until 30 min after it.
 */
object LowMealHintEngine {

    const val MIN_MEAL_G = 13.0
    const val LOW_MGDL = 90.0
    const val SHOW_MS = 30 * 60_000L

    /** The meal the hint is about, or null. [carbs] are entries with the glucose at their time. */
    fun check(now: Long, carbs: List<MealEntry>): MealEntry? =
        carbs.filter { it.time in (now - SHOW_MS)..now && it.grams >= MIN_MEAL_G && it.bgMgdl != null && it.bgMgdl < LOW_MGDL }
            .maxByOrNull { it.time }

    /** True when a meal bolus planned now at [bgMgdl] should get the hint first. */
    fun lowNow(bgMgdl: Double?): Boolean = bgMgdl != null && bgMgdl < LOW_MGDL
}

/** What the learner learned about hypo treatments: the rise in 30 minutes per gram (mg/dL per g) and from how many. */
data class HypoSize(val risePerGMgdl: Double, val treatments: Int)

/**
 * The hypo treatment size. From the hypo treatments of the history it learns how much one gram of fast carbs lifts the
 * glucose in 30 minutes, and from that how many grams are needed to reach about 5.5 mmol/L.
 * Too little -> the low goes on; too much -> a rebound high and then the loop's insulin -> a new low.
 *
 * - A treatment counts when it is [MAX_G] g or less, the glucose is known at it and 30 minutes later, and no meal and no
 *   other treatment is logged from 30 minutes before to 60 minutes after it.
 * - At least [MIN_TREATMENTS] treatments; the median rise per gram is used. A median of 0 or less -> nothing learned.
 * - The suggestion is never under [MIN_G] g (a real low needs real carbs) and never over [MAX_SUGGEST_G] g.
 */
object HypoSizeEngine {

    const val MAX_G = 12.0
    const val MIN_TREATMENTS = 5
    const val MIN_G = 4
    const val MAX_SUGGEST_G = 10
    const val AIM_MGDL = 99.0
    private const val AFTER_STEPS = 6
    private const val BEFORE_FREE = 6
    private const val AFTER_FREE = 12

    fun learn(steps: List<LearnerStep>): HypoSize? {
        val rises = ArrayList<Double>()
        for ((k, s) in steps.withIndex()) {
            if (s.hypoG <= 0.0 || s.hypoG > MAX_G) continue
            if (k - BEFORE_FREE < 0 || k + AFTER_FREE >= steps.size) continue
            val bg0 = s.bgMgdl ?: continue
            val bg30 = steps[k + AFTER_STEPS].bgMgdl ?: continue
            val clean = (k - BEFORE_FREE..k + AFTER_FREE).all { j -> steps[j].mealG <= 0.0 && (j == k || steps[j].hypoG <= 0.0) }
            if (!clean) continue
            rises += (bg30 - bg0) / s.hypoG
        }
        if (rises.size < MIN_TREATMENTS) return null
        val median = rises.sorted().let { r -> if (r.size % 2 == 1) r[r.size / 2] else (r[r.size / 2 - 1] + r[r.size / 2]) / 2 }
        return if (median > 0.0) HypoSize(median, rises.size) else null
    }

    /** Grams for a glucose of [bgMgdl], from what was learned. */
    fun suggest(size: HypoSize, bgMgdl: Double): Int =
        ceil((AIM_MGDL - bgMgdl).coerceAtLeast(0.0) / size.risePerGMgdl).toInt().coerceIn(MIN_G, MAX_SUGGEST_G)
}

/** What kind of sensor hint: the first hours after a change, or a jump too fast to be real. */
enum class SensorHintKind { FIRST_HOURS, JUMP }

/**
 * A hint about the sensor: [changeAt] is the logged sensor change, [at] the time of the reading it is about. For a jump,
 * [fromMgdl] and [toMgdl] are the two readings about 5 minutes apart.
 */
data class SensorHint(val kind: SensorHintKind, val changeAt: Long, val at: Long, val fromMgdl: Double? = null, val toMgdl: Double? = null)

/**
 * The sensor hint. After a sensor change logged in AAPS the first readings can be wrong: a first value far off that falls
 * back within half an hour, or a jump too fast to be real. There are too few sensor changes to learn a rule, so the rule
 * is fixed and careful:
 *
 * - in the first 2 hours after the change: "the values may be wrong";
 * - in the first 24 hours: a change of 1.5 mmol/L or more between two readings about 5 minutes apart is a "jump",
 *   shown for 30 minutes.
 *
 * It never hides a value, never stops an alarm and never changes what the loop does: a real low is worse than a false one.
 */
object SensorHintEngine {

    const val FIRST_HOURS_MS = 2 * 3_600_000L
    const val WATCH_MS = 24 * 3_600_000L
    const val JUMP_MGDL = 27.0

    /** A jump is shown for 30 minutes after its reading. */
    const val JUMP_SHOW_MS = 30 * 60_000L

    /** Two readings count as "5 minutes apart" when the older one is 5 to 7 minutes before the newer one. */
    private const val PAIR_MIN_MS = 5 * 60_000L
    private const val PAIR_MAX_MS = 7 * 60_000L

    /**
     * The hint at [now], or null. [changeAt] is the last logged sensor change (null = none known). [readings] are
     * (time, mg/dL) pairs, oldest first; readings before the change are used only as the older half of a pair.
     * A jump of the last 30 minutes wins over "first hours"; of several jumps the newest is given.
     */
    fun check(now: Long, changeAt: Long?, readings: List<Pair<Long, Double>>): SensorHint? {
        if (changeAt == null || now < changeAt || now - changeAt > WATCH_MS) return null
        var jump: SensorHint? = null
        var older = 0
        for (newer in readings.indices) {
            val (t, v) = readings[newer]
            if (t < changeAt || t > now || t < now - JUMP_SHOW_MS) continue
            // The newest reading that is at least 5 minutes older than this one.
            while (older + 1 < newer && readings[older + 1].first <= t - PAIR_MIN_MS) older++
            val (pt, pv) = readings[older]
            val gap = t - pt
            if (gap in PAIR_MIN_MS..PAIR_MAX_MS && abs(v - pv) >= JUMP_MGDL) jump = SensorHint(SensorHintKind.JUMP, changeAt, t, pv, v)
        }
        if (jump != null) return jump
        if (now - changeAt < FIRST_HOURS_MS) return SensorHint(SensorHintKind.FIRST_HOURS, changeAt, changeAt)
        return null
    }
}

/** What the cannula hint found: the cannula age in hours and the share of readings over 10 mmol/L in the last 6 hours. */
data class CannulaHint(val ageH: Double, val highPct: Double)

/** The share of 5 minute steps over 10 mmol/L in one cannula age band ([fromH] up to [toH] hours; null = no end). */
data class CannulaBand(val fromH: Int, val toH: Int?, val steps: Int, val highPct: Double)

/**
 * The cannula statistics: over 10 mmol/L by cannula age, from the learner history.
 * [hintFromH] is the age from which the hint is shown: the first band from 48 hours on that has 10 points more over 10
 * than the first day, with enough data; [CannulaHintEngine.DEFAULT_AGE_H] when the data do not show it.
 */
data class CannulaStats(val bands: List<CannulaBand>, val hintFromH: Int, val learned: Boolean)

/**
 * The cannula hint. An old cannula often brings more highs. The rule:
 *
 * - the cannula is at least the age the statistics show (from the family's own data, see [stats]; 60 h when the data do
 *   not show it), from the last cannula change logged in AAPS (unknown age = no hint);
 * - in the last 6 hours 40 % or more of the readings are over 10 mmol/L (at least 80 % of the readings there).
 *
 * The hint only shows text ("probably the cannula, consider a change"). Nothing is changed.
 */
object CannulaHintEngine {

    const val DEFAULT_AGE_H = 60
    const val MIN_LEARNED_AGE_H = 48
    const val WINDOW_MS = 6 * 3_600_000L
    const val HIGH_MGDL = 180.0
    const val HIGH_PCT = 40.0
    const val MORE_HIGH_POINTS = 10.0

    /** At least this many 5 minute steps (about 2 days) in a band before it counts. */
    const val MIN_BAND_STEPS = 576
    private val BAND_EDGES = listOf(0, 24, 48, 60, 72)

    /** Readings needed in the window: 80 % of one reading per 5 minutes. */
    private const val MIN_READINGS = 58

    /**
     * The hint at [now], or null. [cannulaChangeAt] is the last cannula change (null = not known). [readings] are
     * (time, mg/dL) pairs; only those of the last 6 hours count, and a reading every minute counts like one per 5 minutes.
     */
    fun check(now: Long, cannulaChangeAt: Long?, readings: List<Pair<Long, Double>>, minAgeH: Int = DEFAULT_AGE_H): CannulaHint? {
        if (cannulaChangeAt == null || cannulaChangeAt > now) return null
        val ageH = (now - cannulaChangeAt) / 3_600_000.0
        if (ageH < minAgeH) return null
        // One value per 5 minute slot (the newest in the slot), so a sensor read every minute is not counted 5 times.
        val slots = readings.filter { it.first in (now - WINDOW_MS)..now }.associate { it.first / 300_000L to it.second }
        if (slots.size < MIN_READINGS) return null
        val highPct = 100.0 * slots.values.count { it > HIGH_MGDL } / slots.size
        return if (highPct >= HIGH_PCT) CannulaHint(ageH, highPct) else null
    }

    /** Over 10 mmol/L by cannula age, and the age the hint starts from. */
    fun stats(steps: List<LearnerStep>): CannulaStats {
        val bands = BAND_EDGES.mapIndexed { i, from ->
            val to = BAND_EDGES.getOrNull(i + 1)
            val inBand = steps.filter { s -> s.bgMgdl != null && s.cannulaAgeH != null && s.cannulaAgeH >= from && (to == null || s.cannulaAgeH < to) }
            CannulaBand(from, to, inBand.size, if (inBand.isEmpty()) 0.0 else 100.0 * inBand.count { it.bgMgdl!! > HIGH_MGDL } / inBand.size)
        }
        val first = bands.first()
        val worse = if (first.steps < MIN_BAND_STEPS) null
        else bands.firstOrNull { it.fromH >= MIN_LEARNED_AGE_H && it.steps >= MIN_BAND_STEPS && it.highPct >= first.highPct + MORE_HIGH_POINTS }
        return CannulaStats(bands, worse?.fromH ?: DEFAULT_AGE_H, worse != null)
    }
}
