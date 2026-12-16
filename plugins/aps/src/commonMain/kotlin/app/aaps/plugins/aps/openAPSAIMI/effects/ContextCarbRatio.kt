package app.aaps.plugins.aps.openAPSAIMI.effects

/**
 * Turns a context factor on the INSULIN for food into a new carb ratio.
 *
 * The factor scales the insulin: 0.90 means 10% less insulin for the same carbs.
 * The carb ratio is grams per unit, so it moves the OTHER way: less insulin means
 * more grams per unit. That is why we divide instead of multiply. Getting this
 * backwards would give a child more insulin for food, so the direction is locked
 * by a test.
 */
object ContextCarbRatio {

    /** Smallest carb ratio we allow after the change, in grams per unit. */
    const val MIN_CR_G_PER_U = 1.0

    /** Largest carb ratio we allow after the change, in grams per unit. */
    const val MAX_CR_G_PER_U = 200.0

    /**
     * @param currentCrGPerU the carb ratio before the change, in grams per unit.
     * @param insulinFactor the factor on the insulin for food. 1.0 = no change.
     * @return the new carb ratio, or null when nothing should change.
     */
    fun newCarbRatio(currentCrGPerU: Double, insulinFactor: Double): Double? {
        if (!currentCrGPerU.isFinite() || currentCrGPerU <= 0.0) return null
        if (!insulinFactor.isFinite() || insulinFactor <= 0.0) return null
        if (insulinFactor == 1.0) return null
        val updated = currentCrGPerU / insulinFactor
        if (!updated.isFinite()) return null
        val safe = updated.coerceIn(MIN_CR_G_PER_U, MAX_CR_G_PER_U)
        return if (safe == currentCrGPerU) null else safe
    }
}
