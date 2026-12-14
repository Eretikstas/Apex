package app.aaps.plugins.aps.openAPSAIMI.ISF

import kotlin.concurrent.Volatile
import kotlin.math.ln

/**
 * The TDD based ISF of AIMI, computed the same way as the AAPS Dynamic ISF
 * (`OpenAPSSMBPlugin`): `1800 / (TDD * adjust% / 100 * ln(BG / divisor + 1))`, with the same
 * TDD mix ([mixTdd]).
 *
 * Before this, AIMI used a plain `1800 / TDD`: no glucose term, and the "DynISF adjustment factor"
 * setting (`DynISFAdjust`) was shown but not used. For a child the 1800 rule gives a much lower
 * ISF than the profile, and there was no way to tune it.
 */
internal object AapsTddIsf {

    private class MixedTdd(val tdd: Double, val atMs: Long)

    @Volatile
    private var lastMixed: MixedTdd? = null

    /**
     * The TDD mix of AAPS: a third from the last 8 hours (the last 4 hours count more), a third
     * from the 7 day average and a third from the last day. `null` when a part is missing.
     */
    fun mixTdd(tdd1D: Double?, tdd7D: Double?, last4H: Double?, last8to4H: Double?): Double? {
        if (tdd1D == null || tdd7D == null || last4H == null || last8to4H == null) return null
        val weightedFromLast8H = (1.4 * last4H + 0.6 * last8to4H) * 3
        val mixed = weightedFromLast8H * 0.33 + tdd7D * 0.34 + tdd1D * 0.33
        return mixed.takeIf { it.isFinite() && it > 0.1 }
    }

    /** Called once per loop tick by the plugin, which can read the TDD history. */
    fun storeMixedTdd(tdd: Double?, nowMs: Long) {
        lastMixed = tdd?.let { MixedTdd(it, nowMs) }
    }

    /** The mixed TDD of this tick when there is a fresh one, else [fallbackTdd]. */
    fun tddForIsf(fallbackTdd: Double, nowMs: Long): Double {
        val m = lastMixed ?: return fallbackTdd
        val ageMs = nowMs - m.atMs
        return if (ageMs in 0..MIXED_TDD_MAX_AGE_MS) m.tdd else fallbackTdd
    }

    private const val MIXED_TDD_MAX_AGE_MS = 15 * 60 * 1000L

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
        // 0 or less is not a valid setting (the key allows 1..300): use 100 %, no change.
        val percent = if (adjustPercent >= 1) adjustPercent else 100
        val adjustedTdd = tdd * percent / 100.0
        val logTerm = ln(bgMgdl / insulinDivisor(peakMinutes) + 1.0)
        if (logTerm <= 0.0) return null
        return 1800.0 / (adjustedTdd * logTerm)
    }
}
