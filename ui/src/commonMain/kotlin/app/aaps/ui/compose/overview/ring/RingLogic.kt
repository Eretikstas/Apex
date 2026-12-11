package app.aaps.ui.compose.overview.ring

import kotlin.math.sqrt

/** The period of the ring and of the statistics next to it. */
enum class RingPeriod(val hours: Int) { H3(3), DAY(24), WEEK(24 * 7) }

/** Time in range of a period, in percent of the readings, and the spread. */
data class RingStats(
    val count: Int,
    val inRangePct: Double,
    val lowPct: Double,
    val veryLowPct: Double,
    val highPct: Double,
    val meanMgdl: Double,
    val cvPct: Double,
)

object RingLogic {

    /** The child's goal ranges: 3.9-10 mmol/L in range, below 3.0 very low. */
    const val LOW_MGDL = 70.0
    const val HIGH_MGDL = 180.0
    const val VERY_LOW_MGDL = 54.0

    fun stats(valuesMgdl: List<Double>): RingStats? {
        val v = valuesMgdl.filter { it > 0 }
        if (v.isEmpty()) return null
        val n = v.size.toDouble()
        val mean = v.sum() / n
        val sd = sqrt(v.sumOf { (it - mean) * (it - mean) } / n)
        return RingStats(
            count = v.size,
            inRangePct = v.count { it >= LOW_MGDL && it <= HIGH_MGDL } * 100.0 / n,
            lowPct = v.count { it < LOW_MGDL } * 100.0 / n,
            veryLowPct = v.count { it < VERY_LOW_MGDL } * 100.0 / n,
            highPct = v.count { it > HIGH_MGDL } * 100.0 / n,
            meanMgdl = mean,
            cvPct = if (mean > 0) sd / mean * 100.0 else 0.0,
        )
    }
}

