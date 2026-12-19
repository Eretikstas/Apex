package app.aaps.plugins.aps.openAPSAIMI.basal

/**
 * The activity basal ceiling: during a declared activity (a "sport" note or an AIMI Activity context)
 * the basal stays at or below profile × `OApsAIMIActivityBasalCapFactor`.
 *
 * Applied twice. Once early, where the basal paths merge (`capBasalRateForCorrectionAggression`), and
 * once at the very end of `setTempBasal`. The early one alone did not bound anything: the dynamic basal
 * multiplier (×0 to ×10) and the PKPD TBR boost run after it. Reported from the field: 4.0 U/h during a
 * SPORT_INTENSE context with a 1.3 U/h profile, where the ceiling was 1.69 U/h.
 *
 * Ceiling only: it never raises a rate and never touches a zero rate. The hyper-during-exercise
 * override (`ExerciseHyperOverridePolicy`) stays below it, at ×1.28 at most.
 */
object ActivityBasalCap {

    data class Result(val rateUph: Double, val capUph: Double?, val applied: Boolean)

    /**
     * The smallest ceiling, as a multiple of profile basal, that is used while
     * `ExerciseHyperOverridePolicy.isHyperRisingDuringExercise` holds.
     *
     * The hyper override exists to let basal correct a rise during a declared activity, but this ceiling
     * ran after it and took the rate back down, so the override changed nothing. Measured on 2026-12-19
     * (build v12): `HYPER_EXERCISE_OVERRIDE: basal x1.00 → x1.10` and then
     * `ACTIVITY_BASAL_CAP[FINAL_BASAL_MERGE]: 2.31→0.33 U/h` on a profile basal of 0.25 U/h, with the SMB
     * stopped at the same time. The rate stays bounded, only higher than the plain activity ceiling
     * (maintainer, 2026-12-19).
     */
    const val HYPER_OVERRIDE_MIN_FACTOR = 4.0

    fun apply(
        rateUph: Double,
        profileBasalUph: Double,
        activityLockoutActive: Boolean,
        factor: Double,
        hyperRisingDuringExercise: Boolean = false,
    ): Result {
        if (!activityLockoutActive || profileBasalUph <= 0.0 || !factor.isFinite() || factor <= 0.0) {
            return Result(rateUph, capUph = null, applied = false)
        }
        val effectiveFactor =
            if (hyperRisingDuringExercise) maxOf(factor, HYPER_OVERRIDE_MIN_FACTOR) else factor
        val capUph = profileBasalUph * effectiveFactor
        return if (rateUph > capUph) Result(capUph, capUph, applied = true) else Result(rateUph, capUph, applied = false)
    }
}
