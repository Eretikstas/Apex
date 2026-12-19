package app.aaps.plugins.aps.openAPSAIMI.basal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The activity ceiling bounds the rate that goes to the pump, and only ever lowers it. */
class ActivityBasalCapTest {

    @Test
    fun theFieldCaseIsBoundToProfileTimesTheFactor() {
        // SPORT_INTENSE, profile 1.3 U/h, factor 1.3: the pump got 4.0 U/h, the ceiling is 1.69 U/h
        val r = ActivityBasalCap.apply(rateUph = 4.0, profileBasalUph = 1.3, activityLockoutActive = true, factor = 1.3)
        assertTrue(r.applied)
        assertEquals(1.69, r.rateUph, 1e-9)
    }

    @Test
    fun aRateBelowTheCeilingIsKept() {
        val r = ActivityBasalCap.apply(rateUph = 1.0, profileBasalUph = 1.3, activityLockoutActive = true, factor = 1.3)
        assertFalse(r.applied)
        assertEquals(1.0, r.rateUph, 1e-9)
    }

    @Test
    fun theHyperExerciseOverrideFitsUnderTheDefaultCeiling() {
        // ExerciseHyperOverridePolicy allows ×1.28 at most: the default ×1.3 ceiling leaves it alone
        val r = ActivityBasalCap.apply(rateUph = 1.3 * 1.28, profileBasalUph = 1.3, activityLockoutActive = true, factor = 1.3)
        assertFalse(r.applied)
    }

    /**
     * Measured on 2026-12-19 (build v12): HYPER_EXERCISE_OVERRIDE raised the basal, then this ceiling
     * took it back to 0.33 U/h on a profile of 0.25 U/h while the SMB was stopped too, so the override
     * changed nothing. While the override holds the ceiling is at least ×2.5.
     */
    @Test
    fun aRisingHyperDuringActivityRaisesTheCeiling() {
        val r = ActivityBasalCap.apply(
            rateUph = 2.31,
            profileBasalUph = 0.25,
            activityLockoutActive = true,
            factor = 1.3,
            hyperRisingDuringExercise = true,
        )
        assertTrue(r.applied)
        assertEquals(0.625, r.rateUph, 1e-9)
        // Without the override the old ceiling stands.
        assertEquals(
            0.325,
            ActivityBasalCap.apply(2.31, 0.25, activityLockoutActive = true, factor = 1.3).rateUph,
            1e-9,
        )
    }

    @Test
    fun aUserFactorAboveTheHyperFloorIsKept() {
        val r = ActivityBasalCap.apply(
            rateUph = 4.0,
            profileBasalUph = 1.0,
            activityLockoutActive = true,
            factor = 3.0,
            hyperRisingDuringExercise = true,
        )
        assertEquals(3.0, r.rateUph, 1e-9)
    }

    @Test
    fun aZeroRateStaysZero() {
        assertEquals(0.0, ActivityBasalCap.apply(0.0, 1.3, activityLockoutActive = true, factor = 1.3).rateUph, 1e-9)
    }

    @Test
    fun withoutADeclaredActivityNothingChanges() {
        val r = ActivityBasalCap.apply(rateUph = 4.0, profileBasalUph = 1.3, activityLockoutActive = false, factor = 1.3)
        assertFalse(r.applied)
        assertNull(r.capUph)
        assertEquals(4.0, r.rateUph, 1e-9)
    }

    @Test
    fun noProfileOrABrokenFactorChangesNothing() {
        assertEquals(4.0, ActivityBasalCap.apply(4.0, 0.0, activityLockoutActive = true, factor = 1.3).rateUph, 1e-9)
        assertEquals(4.0, ActivityBasalCap.apply(4.0, 1.3, activityLockoutActive = true, factor = Double.NaN).rateUph, 1e-9)
    }
}
