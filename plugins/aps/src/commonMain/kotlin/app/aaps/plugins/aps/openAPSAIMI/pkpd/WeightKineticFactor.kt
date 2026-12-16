package app.aaps.plugins.aps.openAPSAIMI.pkpd

/**
 * How much the body weight moves the pkpd scale.
 *
 * A factor above 1.0 raises the fused ISF, so it asks for LESS insulin; below 1.0 it asks for more.
 * The weight is the one the user sets in the main AIMI settings (`key_aimiweight`), so this is the
 * same number that drives AutoDrive and the context situation levers.
 *
 * This used to be `75 / weight`, clamped, and used only from 40 kg up. That had two faults for a
 * child:
 *  - a step: 39.9 kg gave 1.00 and 40.0 kg gave 1.08, so a tenth of a kilo jumped the factor by 8 %;
 *  - `75 / weight` is already past the 1.08 ceiling at any weight under about 69 kg, so every child
 *    from 10 to 69 kg got the exact same 1.08 and the weight told the model nothing between them.
 *
 * Below the adult reference the factor is now an even ramp on the weight itself, from 1.00 at
 * [REFERENCE_WEIGHT_KG] down to [MAX_FACTOR] at [MIN_WEIGHT_KG]. No step is left anywhere, the two
 * halves meet at exactly 1.00 on the reference weight, and the band is the one this always had.
 * At or above the reference the old ratio is kept, so no adult changes.
 */
object WeightKineticFactor {

    /**
     * Lowest body weight used (it was a hard 40 kg cut-off, below which the weight was ignored).
     * Same floor as AutoDrive and the context situation levers, so one weight setting means the
     * same thing everywhere. A lighter weight is treated as this one.
     */
    const val MIN_WEIGHT_KG = 10.0

    /** Highest body weight used. Same ceiling as AutoDrive. */
    const val MAX_WEIGHT_KG = 250.0

    /** Adult reference weight. The factor is exactly 1.0 here, from either side. */
    const val REFERENCE_WEIGHT_KG = 75.0

    /** Factor at [MIN_WEIGHT_KG]. Unchanged ceiling: the lightest patient asks for the least insulin. */
    const val MAX_FACTOR = 1.08

    /** Factor floor for a heavy patient. Unchanged. */
    const val MIN_FACTOR = 0.84

    /** The factor for this weight. A weight that is not a number leaves the scale alone (1.0). */
    fun of(weightKg: Double?): Double {
        val weight = weightKg?.takeIf { it.isFinite() } ?: return 1.0
        val safeWeight = weight.coerceIn(MIN_WEIGHT_KG, MAX_WEIGHT_KG)
        if (safeWeight >= REFERENCE_WEIGHT_KG) {
            return (REFERENCE_WEIGHT_KG / safeWeight).coerceAtLeast(MIN_FACTOR)
        }
        val lightnessShare = (REFERENCE_WEIGHT_KG - safeWeight) / (REFERENCE_WEIGHT_KG - MIN_WEIGHT_KG)
        return 1.0 + (MAX_FACTOR - 1.0) * lightnessShare
    }
}
