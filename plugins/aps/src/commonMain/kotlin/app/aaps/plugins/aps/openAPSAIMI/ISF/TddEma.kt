package app.aaps.plugins.aps.openAPSAIMI.ISF

/** A gap invalidates the rolling estimate. Only insulin totals may enter this calculation. */
internal fun nextTddEma(previous: Double?, sample: Double?, alpha: Double): Double? {
    if (sample == null || !sample.isFinite() || sample <= 0.0) return null
    if (previous == null || !previous.isFinite() || previous <= 0.0) return sample
    return previous + alpha * (sample - previous)
}
