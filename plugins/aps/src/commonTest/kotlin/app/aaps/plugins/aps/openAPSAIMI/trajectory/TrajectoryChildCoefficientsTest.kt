package app.aaps.plugins.aps.openAPSAIMI.trajectory

import app.aaps.plugins.aps.openAPSAIMI.NoOpAapsLogger
import app.aaps.plugins.aps.openAPSAIMI.pkpd.ActivityStage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull

/** The trajectory numbers are the ones of a child: an earlier brake and a small boost. */
class TrajectoryChildCoefficientsTest {

    private val orbit = StableOrbit.fromProfile(targetBg = 100.0, basalRate = 0.2)

    private fun analyze(bg: List<Double>, iob: List<Double>): TrajectoryAnalysis = assertNotNull(
        TrajectoryGuard(NoOpAapsLogger).analyzeTrajectory(
            bg.mapIndexed { i, value ->
                PhaseSpaceState(
                    timestamp = i * 300_000L,
                    bg = value,
                    bgDelta = if (i == 0) 0.0 else value - bg[i - 1],
                    bgAccel = 0.0,
                    insulinActivity = 0.2,
                    iob = iob[i],
                    pkpdStage = ActivityStage.RISING,
                    timeSinceLastBolus = 5,
                )
            },
            orbit,
        ),
    )

    /** Flat glucose while [units] of insulin arrive in 25 minutes. */
    private fun stacking(units: Double) = analyze(List(6) { 115.0 }, List(6) { units * it / 5.0 })

    @Test
    fun oneUnitThatStacksBrakes() {
        assertNotEquals(TrajectoryType.TIGHT_SPIRAL, stacking(0.9).classification)

        val strong = stacking(1.1)
        assertEquals(TrajectoryType.TIGHT_SPIRAL, strong.classification)
        assertEquals(0.5, strong.modulation.smbDamping, 1e-9)
        assertEquals(0.7, strong.modulation.safetyMarginExpand, 1e-9)

        assertEquals(0.3, stacking(1.3).modulation.smbDamping, 1e-9)
    }

    @Test
    fun aFastRiseBoostsTheSmbLimitByTenPercent() {
        val rise = analyze(listOf(150.0, 165.0, 182.0, 200.0, 219.0, 239.0), List(6) { 0.3 })
        assertEquals(TrajectoryType.OPEN_DIVERGING, rise.classification)
        assertEquals(1.10, rise.modulation.smbDamping, 1e-9)
    }

    @Test
    fun aReturnToTheTargetDoesNotRaiseMaxIob() {
        val closing = analyze(listOf(200.0, 182.0, 166.0, 152.0, 140.0, 130.0), List(6) { 0.3 })
        assertEquals(TrajectoryType.CLOSING_CONVERGING, closing.classification)
        assertEquals(1.0, closing.modulation.safetyMarginExpand, 1e-9)
    }
}
