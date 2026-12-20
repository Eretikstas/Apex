package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.plugins.aps.openAPSAIMI.pkpd.ActivityStage
import app.aaps.plugins.aps.openAPSAIMI.pkpd.InsulinActionState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SmbThrottleFromTrendTest {

    private val peak = InsulinActionState.default().copy(activityStage = ActivityStage.PEAK, activityNow = 0.8)

    @Test
    fun fallingOrFlatGlucoseAboveTargetDoesNotTakeTheRisingRule() {
        for (delta in listOf(-3.0, -0.1, 0.0)) {
            val result = throttleFromGlucoseTrend(peak, delta, targetBg = 100.0, currentBg = 140.0)
            assertEquals(0.3, result.smbFactor)
            assertEquals(5, result.intervalAddMin)
            assertTrue("Near peak" in result.reason)
        }
    }

    @Test
    fun aPositiveTrendStillTakesTheUnconfirmedOnsetRule() {
        val result = throttleFromGlucoseTrend(peak, 0.1, targetBg = 100.0, currentBg = 140.0)
        assertEquals(0.6, result.smbFactor)
        assertTrue("Onset unconfirmed" in result.reason)
    }

    @Test
    fun theHighGlucoseRuleKeepsItsOwnPriority() {
        val result = throttleFromGlucoseTrend(peak, -1.0, targetBg = 100.0, currentBg = 200.0)
        assertEquals(0.6, result.smbFactor)
        assertTrue("High BG" in result.reason)
    }

    @Test
    fun aNonFiniteDeltaIsNotARisingTrend() {
        for (delta in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertEquals(0.3, throttleFromGlucoseTrend(peak, delta, 100.0, 140.0).smbFactor)
        }
    }
}
