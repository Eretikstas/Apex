package app.aaps.plugins.learner

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * One day of glucose: in range 3.9-10 (%), under 3.9 (%), over 10 (%), CV (%), mean (mg/dL), the lows of the day and the
 * big swings (glucose turned after moving 2.8 mmol/L or more: one "up then down" is two swings).
 */
data class DayScore(
    val day: Long,
    val inRangePct: Double,
    val lowPct: Double,
    val highPct: Double,
    val cvPct: Double,
    val meanMgdl: Double,
    val lows: Int,
    val swings: Int,
    val readings: Int,
)

/** The day score (AIMI keeps the same numbers for its reactivity learner: TIR, CV, hypo episodes, oscillations). */
object DayScoreEngine {

    const val DAYS = 7
    private const val LOW = 70.0
    private const val HIGH = 180.0
    private const val SWING_MGDL = 50.0
    /** A day with less than 12 h of readings gets no score. */
    private const val MIN_READINGS = 144

    /** [days] = local epoch day of each step, the same size as [steps]. */
    fun scores(steps: List<LearnerStep>, days: List<Long>): List<DayScore> =
        steps.indices.groupBy { days[it] }.mapNotNull { (day, idx) -> score(day, idx.map { steps[it] }) }.sortedBy { it.day }

    fun score(day: Long, steps: List<LearnerStep>): DayScore? {
        val bgs = steps.mapNotNull { it.bgMgdl }
        if (bgs.size < MIN_READINGS) return null
        val n = bgs.size.toDouble()
        val mean = bgs.average()
        val sd = sqrt(bgs.sumOf { (it - mean) * (it - mean) } / n)
        return DayScore(
            day = day,
            inRangePct = 100.0 * bgs.count { it in LOW..HIGH } / n,
            lowPct = 100.0 * bgs.count { it < LOW } / n,
            highPct = 100.0 * bgs.count { it > HIGH } / n,
            cvPct = if (mean > 0) 100.0 * sd / mean else 0.0,
            meanMgdl = mean,
            lows = HypoCauseEngine.events(steps).size,
            swings = swings(bgs),
            readings = bgs.size,
        )
    }

    /** Turning points after a move of [SWING_MGDL] or more. */
    private fun swings(bgs: List<Double>): Int {
        var count = 0
        var extreme = bgs.first()
        var direction = 0
        for (bg in bgs) {
            when (direction) {
                0    -> if (abs(bg - extreme) >= SWING_MGDL) {
                    direction = if (bg > extreme) 1 else -1
                    extreme = bg
                }

                1    -> if (bg > extreme) extreme = bg else if (extreme - bg >= SWING_MGDL) {
                    count++
                    direction = -1
                    extreme = bg
                }

                else -> if (bg < extreme) extreme = bg else if (bg - extreme >= SWING_MGDL) {
                    count++
                    direction = 1
                    extreme = bg
                }
            }
        }
        return count
    }
}
