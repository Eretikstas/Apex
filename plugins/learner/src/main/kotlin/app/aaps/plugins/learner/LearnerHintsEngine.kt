package app.aaps.plugins.learner

/** One hint of the four AIMI advisor rules. The numbers are percent of the readings (or of the insulin for BASAL). */
enum class LearnerHintKind { MANY_LOWS, LOW_TIR, MANY_HIGHS, BASAL_HEAVY }

data class LearnerHint(val kind: LearnerHintKind, val pct: Int, val pct2: Int = 0)

/**
 * Our addition (docs/OUR_CHANGES.md): the four rules of the AIMI Profile Advisor (`advisor/AdvisorMetricRules`, same
 * thresholds), over the last 7 days of the learner history. Hints only: AIMI proposes a smaller Max SMB or a stronger
 * lunch factor, keys that AutoISF does not have, so here no setting is changed.
 * - MANY_LOWS: under 3.9 mmol/L more than 4 % of the time (pct = under 3.9, pct2 = under 3.0);
 * - LOW_TIR: 3.9-10 under 70 % of the time while lows are at most 3 %;
 * - MANY_HIGHS: over 10 more than 20 % of the time while lows are at most 3 %;
 * - BASAL_HEAVY: basal is more than 55 % of all insulin.
 */
object LearnerHintsEngine {

    const val HYPO_PRESSURE = 0.04
    const val LOW_TIR = 0.70
    const val HIGH_ABOVE_180 = 0.20
    const val SAFE_HYPO = 0.03
    const val BASAL_DOMINANT = 0.55

    /** At least one day of readings before any hint. */
    private const val MIN_READINGS = 288

    fun hints(steps: List<LearnerStep>): List<LearnerHint> {
        val bgs = steps.mapNotNull { it.bgMgdl }
        if (bgs.size < MIN_READINGS) return emptyList()
        val n = bgs.size.toDouble()
        val below70 = bgs.count { it < 70.0 } / n
        val below54 = bgs.count { it < 54.0 } / n
        val tir = bgs.count { it in 70.0..180.0 } / n
        val above180 = bgs.count { it > 180.0 } / n
        val total = steps.sumOf { it.insulinU }
        val basal = steps.sumOf { (it.insulinU - it.smbU - it.bolusU).coerceAtLeast(0.0) }
        val out = ArrayList<LearnerHint>()
        fun pct(x: Double) = Math.round(x * 100).toInt()
        if (below70 > HYPO_PRESSURE) out += LearnerHint(LearnerHintKind.MANY_LOWS, pct(below70), pct(below54))
        if (tir < LOW_TIR && below70 <= SAFE_HYPO) out += LearnerHint(LearnerHintKind.LOW_TIR, pct(tir))
        if (above180 > HIGH_ABOVE_180 && below70 <= SAFE_HYPO) out += LearnerHint(LearnerHintKind.MANY_HIGHS, pct(above180))
        if (total > 0.0 && basal / total > BASAL_DOMINANT) out += LearnerHint(LearnerHintKind.BASAL_HEAVY, pct(basal / total))
        return out
    }
}
