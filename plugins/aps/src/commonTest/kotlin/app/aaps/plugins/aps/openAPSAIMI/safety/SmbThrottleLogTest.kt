package app.aaps.plugins.aps.openAPSAIMI.safety

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SmbThrottleLogTest {

    private val input = AimiSmbFinalizeMath.Input(
        proposedUnits = 1.0,
        throttle = AimiSmbFinalizeMath.Throttle(0.3, 5, true, "test"),
    )

    private fun check(input: AimiSmbFinalizeMath.Input, factor: Double, floor: String, applied: Boolean) {
        val result = AimiSmbFinalizeMath.decide(input)
        assertEquals(factor, result.chainThrottleFactor)
        val line = result.logs.single { it.startsWith("PKPD_THROTTLE ") }
        assertTrue("rawSmbFactor=" in line)
        assertTrue("floor=$floor " in line, line)
        assertTrue("floorApplied=$applied " in line, line)
    }

    @Test
    fun noPriorityShowsTheRawFactorAndNoFloor() {
        check(input, 0.3, "none", false)
    }

    @Test
    fun mealPriorityShowsBothFactorsAndItsFloor() {
        val case = input.copy(rbtMealPriority = true)
        check(case, 0.8, "0.80", true)
        val line = AimiSmbFinalizeMath.decide(case).logs.single { it.startsWith("PKPD_THROTTLE ") }
        assertTrue("rawSmbFactor=0.30" in line, line)
        assertTrue("smbFactor=0.80" in line, line)
    }

    @Test
    fun highTrajectoryShowsItsOwnFloor() {
        check(input.copy(hyperReleaseFloorU = 0.1), 0.88, "0.88", true)
    }

    @Test
    fun aFactorAboveTheFloorIsNotRaised() {
        check(input.copy(rbtMealPriority = true, throttle = input.throttle.copy(smbFactor = 0.9)), 0.9, "0.80", false)
    }
}
