package app.aaps.plugins.aps.openAPSAIMI.basal

/**
 * The AIMI context basal ceiling: when a situation of the AIMI Context module asks for less basal
 * (movement, hypo recovery, alcohol), the basal stays at or below profile x factor.
 *
 * Applied at the very end of `setTempBasal`, next to [ActivityBasalCap], because that is the one
 * point every basal path merges into. Everything that can raise the rate (the dynamic basal
 * multiplier, the PKPD boost, AdaptiveBasal, the endocrine amp, the coffee floor) has already run,
 * so a ceiling set here can no longer be written over.
 *
 * Ceiling only: it never raises a rate and never touches a zero rate. A factor of 1.0 or more is
 * ignored, so the "more basal" direction can not be reached through this object at all.
 */
object ContextBasalCap {

    data class Result(val rateUph: Double, val capUph: Double?, val applied: Boolean)

    /**
     * @param rateUph the rate the basal schedule settled on.
     * @param profileBasalUph the profile basal, the ceiling is relative to it.
     * @param factor the situation basal factor. Only a value below 1.0 does anything.
     */
    fun apply(rateUph: Double, profileBasalUph: Double, factor: Double): Result {
        if (!factor.isFinite() || factor >= 1.0 || factor < 0.0) {
            return Result(rateUph, capUph = null, applied = false)
        }
        if (profileBasalUph <= 0.0 || !rateUph.isFinite() || rateUph <= 0.0) {
            return Result(rateUph, capUph = null, applied = false)
        }
        val capUph = profileBasalUph * factor
        return if (rateUph > capUph) Result(capUph, capUph, applied = true) else Result(rateUph, capUph, applied = false)
    }
}
