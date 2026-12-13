package app.aaps.ui.compose.overview.ring

import kotlin.math.PI
import kotlin.math.atan2

/** One glucose value on the 24 hour dial: minutes after local midnight and the value in mg/dL. */
data class ClockPoint(val minuteOfDay: Int, val mgdl: Double)

/** What happened in one hour of today, shown when the user taps that hour on the dial. */
data class ClockHourSummary(
    val hour: Int,
    val start: Long,
    val end: Long,
    val minMgdl: Double?,
    val maxMgdl: Double?,
    val bolusU: Double,
    val smbU: Double,
    val carbsG: Double,
)

/** The maths of the 24 hour dial ("Часы", user 13.12). Midnight is at the top and the day runs clockwise. */
object RingClockLogic {

    const val MINUTES_PER_DAY = 24 * 60

    /** The dial scale: 2.0 mmol/L at the inner edge, 15.0 mmol/L at the outer edge. */
    const val SCALE_MIN_MGDL = 36.0
    const val SCALE_MAX_MGDL = 270.0

    /** How far the loop prediction is drawn after now. */
    const val PREDICTION_MINUTES = 120

    /** Angle in degrees as the canvas counts them (0 = 3 o'clock, clockwise) for a minute of the day. */
    fun angleDeg(minuteOfDay: Double): Double = minuteOfDay / MINUTES_PER_DAY * 360.0 - 90.0

    /** Radius for a glucose value between the inner and the outer radius of the band; out of scale values stay on the edge. */
    fun radius(mgdl: Double, inner: Float, outer: Float): Float {
        val f = ((mgdl - SCALE_MIN_MGDL) / (SCALE_MAX_MGDL - SCALE_MIN_MGDL)).coerceIn(0.0, 1.0)
        return (inner + (outer - inner) * f).toFloat()
    }

    /** The hour (0-23) under a tap at (x, y) on a dial with its middle at (cx, cy). */
    fun hourAt(x: Float, y: Float, cx: Float, cy: Float): Int {
        // atan2 of (dx, -dy) gives 0 at the top and grows clockwise.
        var deg = atan2((x - cx).toDouble(), (cy - y).toDouble()) * 180.0 / PI
        if (deg < 0) deg += 360.0
        return (deg / 15.0).toInt().coerceIn(0, 23)
    }

    /** Today's values as dial points: only those between midnight and the end of the day, in time order. */
    fun points(values: List<Pair<Long, Double>>, midnight: Long): List<ClockPoint> =
        values.asSequence()
            .filter { it.second > 0 && it.first >= midnight && it.first < midnight + MINUTES_PER_DAY * 60_000L }
            .sortedBy { it.first }
            .map { ClockPoint(((it.first - midnight) / 60_000L).toInt(), it.second) }
            .toList()

    /**
     * The one prediction line of the dial, picked like the loop's main line: with carbs the COB line, then the UAM line,
     * then the IOB line. [series] maps the line name to its (time, mg/dL) values. Only the next [PREDICTION_MINUTES].
     */
    fun prediction(series: Map<String, List<Pair<Long, Double>>>, now: Long, midnight: Long): List<ClockPoint> {
        val line = PREDICTION_ORDER.firstNotNullOfOrNull { name -> series[name]?.takeIf { it.isNotEmpty() } } ?: return emptyList()
        return line.asSequence()
            .filter { it.second > 0 && it.first > now && it.first <= now + PREDICTION_MINUTES * 60_000L }
            .sortedBy { it.first }
            .map { ClockPoint(((it.first - midnight) / 60_000L).toInt(), it.second) }
            .toList()
    }

    /** The prediction lines, most telling first. Names of `SourceSensor` text values. */
    val PREDICTION_ORDER = listOf("COBPrediction", "aCOBPrediction", "UAMPrediction", "IOBPrediction", "ZTPrediction")

    /** Start and end time of an hour of the day that starts at [midnight]. */
    fun hourWindow(hour: Int, midnight: Long): Pair<Long, Long> = (midnight + hour * 3_600_000L) to (midnight + (hour + 1) * 3_600_000L)
}
