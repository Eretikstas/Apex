package app.aaps.plugins.learner

/** The likely cause of one low, by the first rule that fits (see [HypoCauseEngine]). */
enum class HypoCause { SENSOR, REBOUND, MEAL_BOLUS, SMB, CANNULA, FASTING, OTHER }

/** One low: when it started, its lowest glucose (mg/dL), how long it lasted and the likely cause. */
data class HypoEvent(val start: Long, val minMgdl: Double, val minutes: Int, val cause: HypoCause)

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
            out += HypoEvent(steps[start].time, min, (end - start + 1) * 5, cause(steps, start, end))
            k = j + 1
        }
        return out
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
