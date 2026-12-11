package app.aaps.plugins.learner

import kotlin.math.abs

/** The likely causes of a high, after the AIMI causal map (`patient/CausalStatePosterior.kt`). */
enum class HighCause { MEAL_BOLUSED, MEAL_NO_BOLUS, MEAL_NOT_ENTERED, LONG_MEAL, DAWN, AFTER_LOW, RESISTANCE, OLD_CANNULA, SENSOR, UNKNOWN }

/**
 * One high: glucose at 10.0 mmol/L (180 mg/dL) or more for 15 min or longer. [riseStart] is where the rise began: the last
 * reading of the 3 h before near the lowest one. [probs] holds every cause with its weight 0..1; [cause] is the strongest, UNKNOWN under 0.20.
 */
data class HighEvent(
    val start: Long,
    val riseStart: Long,
    val peakMgdl: Double,
    val minutes: Int,
    val cause: HighCause,
    val confidence: Double,
    val probs: Map<HighCause, Double>,
) {

    /** The second cause, when it is strong too (0.40 or more). */
    val second: HighCause?
        get() = probs.entries.filter { it.key != cause && it.value >= HighCauseEngine.SECOND_MIN }.maxByOrNull { it.value }?.key
}

/**
 * The causal map of the learner, report only: for each high, how likely each cause is. Not the AIMI code (that needs
 * the whole AIMI physiology, heart rate and body temperature); the same idea on the data the learner has: glucose,
 * insulin, carbs, the hour and the cannula age. Every cause collects signals 0..1 that are joined the AIMI way
 * (1 - product of (1 - signal)), the strongest wins when it reaches 0.20, as in AIMI.
 *
 * Signals:
 * - MEAL_BOLUSED: meal carbs in the 90 min before the rise to the start of the high, with a bolus near them;
 * - MEAL_NO_BOLUS: 10 g or more of meal carbs there and no bolus from 30 min before to 30 min after them;
 * - MEAL_NOT_ENTERED: a fast rise (1.3 mg/dL a minute or more) by day (07-22 h) with no carbs in the 3 h before;
 * - LONG_MEAL: meal carbs 1.5 to 5 h before the rise and none nearer, the rise slow (fat and protein);
 * - DAWN: the rise starts at 03-09 h, no carbs in the 3 h before, no low before;
 * - AFTER_LOW: a low (under 3.9) in the 3 h before the rise or hypo carbs in the 2 h before (AIMI post-hypo recovery);
 * - RESISTANCE: the high lasts 3 h or more with 0.5 U or more of bolus and SMB in it, and glucose did not come down
 *   by a third of the rise; no carbs in it (AIMI stress / illness resistance);
 * - OLD_CANNULA: cannula older than 60 h (more over 72 h), stronger with resistance;
 * - SENSOR: a jump of 2.2 mmol/L or more in 5 min in the rise or the high, or a third of the readings missing.
 */
object HighCauseEngine {

    const val DAYS = 7
    const val HIGH_MGDL = 180.0
    const val SECOND_MIN = 0.40
    private const val DOMINANT_MIN = 0.20
    private const val LOW_MGDL = 70.0
    private const val FAST_RISE = 1.3   // mg/dL a minute
    private const val SLOW_RISE = 0.6
    private const val JUMP_MGDL = 40.0
    private const val MIN_CARBS_G = 10.0
    private const val MIN_INSULIN_U = 0.5
    private const val RISE_START_SLACK = 5.0

    fun events(steps: List<LearnerStep>): List<HighEvent> {
        val out = ArrayList<HighEvent>()
        var k = 0
        while (k < steps.size) {
            if (!highRun(steps, k)) {
                k++
                continue
            }
            val start = k
            var end = k
            var below = 0
            var j = k + 1
            while (j < steps.size) {
                val b = steps[j].bgMgdl
                if (b != null && b >= HIGH_MGDL) {
                    below = 0
                    end = j
                } else if (b != null) {
                    below++
                    if (below >= 3) break
                }
                j++
            }
            out += event(steps, start, end)
            k = j + 1
        }
        return out
    }

    /** Three readings in a row at 10.0 or more from [k]. */
    private fun highRun(steps: List<LearnerStep>, k: Int): Boolean =
        k + 2 < steps.size && (k..k + 2).all { (steps[it].bgMgdl ?: 0.0) >= HIGH_MGDL }

    private fun event(steps: List<LearnerStep>, start: Int, end: Int): HighEvent {
        // Where the rise began: the last reading of the 3 h before that is within 5 mg/dL of the lowest one, so a long
        // flat stretch before the rise does not make the rise look slow.
        val before = (maxOf(0, start - 36)..start).filter { steps[it].bgMgdl != null }
        val lowest = before.minOfOrNull { steps[it].bgMgdl!! }
        val rise = if (lowest == null) start else before.last { steps[it].bgMgdl!! <= lowest + RISE_START_SLACK }
        val riseFrom = steps[rise].bgMgdl ?: HIGH_MGDL
        val riseMin = maxOf(5, (start - rise) * 5)
        val riseRate = ((steps[start].bgMgdl ?: HIGH_MGDL) - riseFrom) / riseMin
        val peakIdx = (start..end).maxByOrNull { steps[it].bgMgdl ?: 0.0 } ?: start
        val peak = steps[peakIdx].bgMgdl ?: HIGH_MGDL
        val minutes = (end - start + 1) * 5
        val hour = steps[rise].hour

        fun range(from: Int, to: Int) = (maxOf(0, from)..minOf(steps.size - 1, to))
        val nearCarbsIdx = range(rise - 18, start).filter { steps[it].mealG > 0.0 }
        val nearCarbs = nearCarbsIdx.sumOf { steps[it].mealG }
        val lateCarbs = range(rise - 60, rise - 19).sumOf { steps[it].mealG }
        val carbs3h = range(rise - 36, start).sumOf { steps[it].mealG }
        val bolusNearCarbs = nearCarbsIdx.any { c -> range(c - 6, c + 6).any { steps[it].bolusU > 0.0 } }
        val lowBefore = range(rise - 36, rise).any { (steps[it].bgMgdl ?: Double.MAX_VALUE) < LOW_MGDL } ||
            range(rise - 24, start).any { steps[it].hypoG > 0.0 }
        val insulinIn = range(start, end).sumOf { steps[it].bolusU + steps[it].smbU }
        val carbsIn = range(start, end).sumOf { steps[it].mealG }
        val endBg = steps[end].bgMgdl ?: peak
        val cameDown = peak - endBg >= (peak - riseFrom) / 3.0
        val cannula = steps[start].cannulaAgeH
        var jump = false
        var prev: Double? = null
        var missing = 0
        for (i in range(rise, end)) {
            val b = steps[i].bgMgdl
            if (b == null) {
                missing++
                prev = null
                continue
            }
            if (prev != null && abs(b - prev) >= JUMP_MGDL) jump = true
            prev = b
        }
        val missingShare = missing.toDouble() / range(rise, end).count()

        val resistance = if (minutes >= 180 && insulinIn >= MIN_INSULIN_U && !cameDown && carbsIn == 0.0)
            join(0.50, if (minutes >= 240) 0.25 else 0.0) else 0.0
        val probs = linkedMapOf(
            HighCause.MEAL_BOLUSED to if (nearCarbs > 0.0 && bolusNearCarbs) join(0.55, if (riseRate >= FAST_RISE) 0.25 else 0.0) else 0.0,
            HighCause.MEAL_NO_BOLUS to if (nearCarbs >= MIN_CARBS_G && !bolusNearCarbs) join(0.65, if (riseRate >= FAST_RISE) 0.20 else 0.0) else 0.0,
            HighCause.MEAL_NOT_ENTERED to if (carbs3h == 0.0 && hour in 7..21)
                when {
                    riseRate >= FAST_RISE -> 0.65
                    riseRate > SLOW_RISE  -> 0.35
                    else                  -> 0.0
                } else 0.0,
            HighCause.LONG_MEAL to if (lateCarbs > 0.0 && nearCarbs == 0.0) (if (riseRate <= SLOW_RISE) 0.55 else 0.30) else 0.0,
            HighCause.DAWN to if (hour in 3..8 && carbs3h == 0.0 && !lowBefore) join(0.45, if (riseRate <= SLOW_RISE) 0.25 else 0.0) else 0.0,
            HighCause.AFTER_LOW to if (lowBefore) 0.75 else 0.0,
            HighCause.RESISTANCE to resistance,
            HighCause.OLD_CANNULA to when {
                cannula == null -> 0.0
                cannula >= 72.0 -> join(0.40, resistance * 0.5)
                cannula >= 60.0 -> join(0.25, resistance * 0.5)
                else            -> 0.0
            },
            HighCause.SENSOR to join(if (jump) 0.60 else 0.0, if (missingShare >= 1.0 / 3.0) 0.40 else 0.0),
        )
        val top = probs.maxByOrNull { it.value }!!
        val cause = if (top.value >= DOMINANT_MIN) top.key else HighCause.UNKNOWN
        return HighEvent(steps[start].time, steps[rise].time, peak, minutes, cause, top.value, probs)
    }

    /** AIMI `combineSignals`: independent signals joined as 1 - product of (1 - signal). */
    private fun join(vararg values: Double): Double {
        var neutral = 1.0
        for (v in values) neutral *= 1.0 - v.coerceIn(0.0, 1.0)
        return (1.0 - neutral).coerceIn(0.0, 1.0)
    }
}
