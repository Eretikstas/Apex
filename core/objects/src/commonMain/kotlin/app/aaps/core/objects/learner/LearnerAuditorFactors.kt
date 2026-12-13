package app.aaps.core.objects.learner

/**
 * Our addition (docs/OUR_CHANGES.md): how AutoISF (and the learner screen) use the answer of the AI auditor (our port of the AIMI auditor in
 * the learner).
 *
 * The learner audits each AutoISF run after it is done and writes the answer for the next run. Here the answer is only
 * read, with these rules:
 * - it is used only while the auditor is on and only for [MAX_AGE_MS] after the learner wrote it;
 * - SMB and temp basal factors can only lower the dose (a factor above 1.0 is read as 1.0);
 * - the ISF factor is used only when the user allowed it. A factor below 1.0 means a lower ISF, so more insulin. It is
 *   refused here once more when glucose is under [ISF_RAISE_MIN_BG_MGDL], falls, or a calm rule is on. A factor above
 *   1.0 (less insulin) is always allowed.
 */
object LearnerAuditorFactors {

    /** One loop run and a little more: an older answer belongs to an older situation. */
    const val MAX_AGE_MS: Long = 6 * 60_000L

    /** The auditor's own bounds for the ISF factor (AIMI `AuditorProfileFactorLimits`). */
    const val ISF_FACTOR_MIN: Double = 0.85
    const val ISF_FACTOR_MAX: Double = 1.15

    /** AIMI refuses more insulin from the auditor under 120 mg/dL. */
    const val ISF_RAISE_MIN_BG_MGDL: Double = 120.0

    /** The SMB and temp basal factors to use now; 1.0 means no change. */
    data class Doses(val smb: Double, val tbr: Double) {

        val neutral: Boolean get() = smb == 1.0 && tbr == 1.0
    }

    fun doses(enabled: Boolean, smbFactor: Double, tbrFactor: Double, writtenAt: Long, now: Long): Doses {
        if (!enabled || !fresh(writtenAt, now)) return Doses(1.0, 1.0)
        return Doses(downOnly(smbFactor), downOnly(tbrFactor))
    }

    /**
     * The ISF factor to use now; 1.0 means no change.
     *
     * @param calm true while one of our calm rules holds the ISF (after a low, after a meal).
     */
    fun isf(
        enabled: Boolean,
        allowed: Boolean,
        factor: Double,
        writtenAt: Long,
        now: Long,
        bgMgdl: Double,
        deltaMgdl: Double,
        shortAvgDeltaMgdl: Double,
        calm: Boolean,
    ): Double {
        if (!enabled || !allowed || !fresh(writtenAt, now) || !factor.isFinite()) return 1.0
        val bounded = factor.coerceIn(ISF_FACTOR_MIN, ISF_FACTOR_MAX)
        if (bounded >= 1.0) return bounded
        val falling = deltaMgdl < 0.0 || shortAvgDeltaMgdl < 0.0
        if (bgMgdl < ISF_RAISE_MIN_BG_MGDL || falling || calm) return 1.0
        return bounded
    }

    private fun fresh(writtenAt: Long, now: Long): Boolean = writtenAt > 0L && now >= writtenAt && now - writtenAt <= MAX_AGE_MS

    private fun downOnly(factor: Double): Double = if (factor.isFinite()) factor.coerceIn(0.0, 1.0) else 1.0
}
