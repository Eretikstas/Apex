package app.aaps.plugins.aps.openAPSAIMI.ISF

import kotlin.math.ln

/**
 * The TDD based ISF of AIMI, computed the same way as the AAPS Dynamic ISF
 * (`OpenAPSSMBPlugin`): `1800 / (TDD * adjust% / 100 * ln(BG / divisor + 1))`.
 *
 * Before this, AIMI used a plain `1800 / TDD`: no glucose term, and the "DynISF adjustment factor"
 * setting (`DynISFAdjust`) was shown but not used. For a child the 1800 rule gives a much lower
 * ISF than the profile, and there was no way to tune it.
 */
internal object AapsTddIsf {

    /** Same table as AAPS: the faster the insulin, the smaller the divisor. */
    fun insulinDivisor(peakMinutes: Double?): Int = when {
        peakMinutes == null || !peakMinutes.isFinite() -> 75
        peakMinutes > 65                               -> 55
        peakMinutes > 50                               -> 65
        else                                           -> 75
    }

    /**
     * @param tdd total daily insulin, U.
     * @param bgMgdl current glucose, mg/dL.
     * @param peakMinutes insulin peak of the profile, minutes; `null` when not known.
     * @param adjustPercent the `DynISFAdjust` setting, percent (100 = no change).
     * @return ISF in mg/dL per U, or `null` when an input is not usable.
     */
    fun isf(tdd: Double, bgMgdl: Double, peakMinutes: Double?, adjustPercent: Int): Double? {
        if (!tdd.isFinite() || tdd <= 0.1) return null
        if (!bgMgdl.isFinite() || bgMgdl <= 0.0) return null
        val adjustedTdd = tdd * adjustPercent.coerceAtLeast(1) / 100.0
        val logTerm = ln(bgMgdl / insulinDivisor(peakMinutes) + 1.0)
        if (logTerm <= 0.0) return null
        return 1800.0 / (adjustedTdd * logTerm)
    }
}
