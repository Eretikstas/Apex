package app.aaps.plugins.learner

/** The likely cause of one low, by the first rule that fits (see [HypoCauseEngine]). */
enum class HypoCause { SENSOR, REBOUND, MEAL_BOLUS, SMB, CANNULA, FASTING, OTHER }

/**
 * One low: when it started, its lowest glucose (mg/dL), how long it lasted and the likely cause.
 *
 * What came after it, by the rules of AIMI `report/EpisodeDetector` (our addition, docs/OUR_CHANGES.md): the highest
 * glucose in the 3 h after its end, the minutes until glucose was back at 5.6 mmol/L (null when it was not, in the 3 h)
 * and the minutes the sensor saw after it without a gap of more than 15 min.
 */
data class HypoEvent(
    val start: Long,
    val minMgdl: Double,
    val minutes: Int,
    val cause: HypoCause,
    val severe: Boolean = false,
    val reboundPeakMgdl: Double? = null,
    val recoveryMinutes: Int? = null,
    val afterDataMinutes: Int = 0,
) {

    /** Glucose went above 13.9 mmol/L after the low (AIMI rebound). */
    val rebound: Boolean get() = (reboundPeakMgdl ?: 0.0) > HypoCauseEngine.REBOUND_MGDL

    /** Glucose stayed under 5.6 mmol/L more than 45 min after the low; missing data is not a slow recovery (AIMI). */
    val slowRecovery: Boolean
        get() = recoveryMinutes?.let { it > HypoCauseEngine.SLOW_RECOVERY_MIN } ?: (afterDataMinutes > HypoCauseEngine.SLOW_RECOVERY_MIN)
}

/**
 * The cause of each low (glucose under 3.9 mmol/L) in the history, report only. Rules, the first that fits wins:
 * - SENSOR: glucose fell 2.2 mmol/L or more in 5 minutes into the low and is back above 3.9 within 15 minutes;
 * - REBOUND: hypo carbs in the 3 h before (a low after the treatment of a low: low -> spike -> insulin -> low);
 * - MEAL_BOLUS: a normal bolus of 0.3 U or more in the 2.5 h before;
 * - SMB: SMB of 0.3 U or more together in the 2 h before;
 * - CANNULA: a cannula changed less than 3 h before;
 * - FASTING: no bolus, SMB or carbs in the 3 h before (the basal alone);
 * - OTHER: none of these.
 * A low ends when glucose is back at 3.9 or more for 15 minutes.
 */
object HypoCauseEngine {

    const val DAYS = 7
    private const val LOW_MGDL = 70.0
    private const val SENSOR_DROP_MGDL = 40.0
    private const val MIN_DOSE_U = 0.3

    /** AIMI `EpisodeDetector` values: severe under 54 mg/dL for 15 min, the 3 h after a low, rebound, recovered, slow. */
    const val SEVERE_MGDL = 54.0
    const val REBOUND_MGDL = 250.0
    const val RECOVERED_MGDL = 100.0
    const val SLOW_RECOVERY_MIN = 45
    private const val AFTER_MS = 3L * 3_600_000L
    private const val MAX_GAP_MS = 15L * 60_000L

    fun events(steps: List<LearnerStep>): List<HypoEvent> {
        val out = ArrayList<HypoEvent>()
        var k = 0
        while (k < steps.size) {
            val bg = steps[k].bgMgdl
            if (bg == null || bg >= LOW_MGDL) {
                k++
                continue
            }
            val start = k
            var end = k
            var min: Double = bg
            var above = 0
            var j = k + 1
            while (j < steps.size) {
                val b = steps[j].bgMgdl
                if (b != null && b < LOW_MGDL) {
                    above = 0
                    end = j
                    if (b < min) min = b
                } else if (b != null) {
                    above++
                    if (above >= 3) break
                }
                j++
            }
            out += after(steps, start, end, HypoEvent(steps[start].time, min, (end - start + 1) * 5, cause(steps, start, end)))
            k = j + 1
        }
        return out
    }

    /** Adds what came after the low (AIMI `EpisodeDetector.hyposOf`). */
    private fun after(steps: List<LearnerStep>, start: Int, end: Int, event: HypoEvent): HypoEvent {
        var run = 0
        var severe = false
        for (k in start..end) {
            val b = steps[k].bgMgdl ?: continue
            run = if (b < SEVERE_MGDL) run + 1 else 0
            if (run >= 3) severe = true
        }
        val endMs = steps[end].time
        var peak: Double? = null
        var recovery: Int? = null
        var seen = endMs
        var gapFree = true
        for (k in end + 1 until steps.size) {
            val s = steps[k]
            if (s.time > endMs + AFTER_MS) break
            val b = s.bgMgdl ?: continue
            if (gapFree && s.time - seen > MAX_GAP_MS) gapFree = false
            if (gapFree) seen = s.time
            if (peak == null || b > peak) peak = b
            if (recovery == null && b >= RECOVERED_MGDL) recovery = ((s.time - endMs) / 60_000L).toInt()
        }
        return event.copy(severe = severe, reboundPeakMgdl = peak, recoveryMinutes = recovery, afterDataMinutes = ((seen - endMs) / 60_000L).toInt())
    }

    private fun cause(steps: List<LearnerStep>, start: Int, end: Int): HypoCause {
        fun sumBack(steps5: Int, f: (LearnerStep) -> Double) = (maxOf(0, start - steps5) until start).sumOf { f(steps[it]) }
        val before = steps.getOrNull(start - 1)?.bgMgdl
        val first = steps[start].bgMgdl ?: LOW_MGDL
        val after = steps.getOrNull(end + 3)?.bgMgdl
        if (before != null && before - first >= SENSOR_DROP_MGDL && end - start <= 2 && (after == null || after >= LOW_MGDL)) return HypoCause.SENSOR
        if (sumBack(36) { it.hypoG } > 0.0) return HypoCause.REBOUND
        if ((maxOf(0, start - 30) until start).any { steps[it].bolusU >= MIN_DOSE_U }) return HypoCause.MEAL_BOLUS
        if (sumBack(24) { it.smbU } >= MIN_DOSE_U) return HypoCause.SMB
        if ((steps[start].cannulaAgeH ?: Double.MAX_VALUE) < 3.0) return HypoCause.CANNULA
        if (sumBack(36) { it.bolusU + it.smbU + it.mealG } == 0.0) return HypoCause.FASTING
        return HypoCause.OTHER
    }
}
