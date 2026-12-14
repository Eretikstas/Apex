package app.aaps.plugins.aps.openAPSAIMI.autodrive

import app.aaps.core.keys.DoubleKey
import app.aaps.plugins.aps.openAPSAIMI.autodrive.models.AutoDriveState
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * AutoDrive must use the real body weight of a child.
 *
 * The weight sets the MPC dose cap (`MpcController`: weight x U/kg per 5 min) and the
 * meal appearance cap (`ContinuousStateEstimator`: weight / 10 x 1.5). A weight that is
 * raised to an adult floor makes both caps looser, so AutoDrive may give more insulin.
 */
class AutoDriveChildWeightTest {

    private val childWeightKg = 22.0

    @Test
    fun createSafe_keeps_the_weight_of_a_child() {
        val state = AutoDriveState.createSafe(bg = 150.0, bgVelocity = 0.0, iob = 0.5, patientWeightKg = childWeightKg)

        assertEquals(childWeightKg, state.patientWeightKg, 1e-9)
    }

    @Test
    fun constructor_accepts_the_weight_of_a_child() {
        val state = AutoDriveState(bg = 150.0, bgVelocity = 0.0, iob = 0.5, patientWeightKg = childWeightKg, physiologicalStressMask = DoubleArray(0))

        assertEquals(childWeightKg, state.patientWeightKg, 1e-9)
    }

    @Test
    fun mpc_weight_cap_follows_the_weight_of_a_child() {
        val uPerKg = DoubleKey.OApsAIMIMpcInsulinUPerKgPerStep.defaultValue
        val state = AutoDriveState.createSafe(bg = 150.0, bgVelocity = 0.0, iob = 0.5, patientWeightKg = childWeightKg)

        // Same formula as the weight cap in MpcController.
        val weightCap = state.patientWeightKg * uPerKg

        assertEquals(childWeightKg * uPerKg, weightCap, 1e-9)
    }

    @Test
    fun meal_appearance_cap_follows_the_weight_of_a_child() {
        val state = AutoDriveState.createSafe(bg = 150.0, bgVelocity = 0.0, iob = 0.5, patientWeightKg = childWeightKg)

        // Same base formula as the Ra cap in ContinuousStateEstimator.
        val baseMaxRa = (state.patientWeightKg / 10.0) * 1.5

        assertEquals((childWeightKg / 10.0) * 1.5, baseMaxRa, 1e-9)
    }

    @Test
    fun fallback_state_keeps_the_weight_of_a_child() {
        // A glucose value that is not a number makes the normal state fail, so createSafe returns the fallback state.
        val state = AutoDriveState.createSafe(bg = Double.NaN, bgVelocity = 0.0, iob = 0.5, patientWeightKg = childWeightKg)

        assertEquals(100.0, state.bg, 1e-9)
        assertEquals(childWeightKg, state.patientWeightKg, 1e-9)
    }

    @Test
    fun fallback_state_uses_a_low_weight_when_the_weight_is_not_a_number() {
        val state = AutoDriveState.createSafe(bg = 150.0, bgVelocity = 0.0, iob = 0.5, patientWeightKg = Double.NaN)

        assertEquals(AutoDriveState.FALLBACK_WEIGHT_KG, state.patientWeightKg, 1e-9)
    }
}
