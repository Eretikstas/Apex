package app.aaps.plugins.aps.openAPSAIMI.ISF

import kotlin.math.ln
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AapsTddIsfTest {

    @Test
    fun sameFormulaAsAapsDynamicIsf() {
        // Rapid insulin (peak 75 min) -> divisor 55. TDD 14.5 U, glucose 126 mg/dL, adjust 100 %.
        val expected = 1800.0 / (14.5 * ln(126.0 / 55 + 1))
        assertEquals(expected, AapsTddIsf.isf(14.5, 126.0, 75.0, 100)!!, 1e-9)
    }

    @Test
    fun lowerAdjustPercentGivesHigherIsf() {
        val full = AapsTddIsf.isf(14.5, 126.0, 75.0, 100)!!
        val half = AapsTddIsf.isf(14.5, 126.0, 75.0, 50)!!
        assertEquals(full * 2, half, 1e-9)
    }

    @Test
    fun divisorFollowsTheInsulinPeak() {
        assertEquals(55, AapsTddIsf.insulinDivisor(75.0))
        assertEquals(65, AapsTddIsf.insulinDivisor(55.0))
        assertEquals(75, AapsTddIsf.insulinDivisor(45.0))
        assertEquals(75, AapsTddIsf.insulinDivisor(null))
    }

    @Test
    fun unusableInputGivesNull() {
        assertNull(AapsTddIsf.isf(0.0, 126.0, 75.0, 100))
        assertNull(AapsTddIsf.isf(14.5, Double.NaN, 75.0, 100))
    }

    @Test
    fun tddMixIsTheSameAsAaps() {
        // (1.4 * 3 + 0.6 * 2) * 3 = 16.2 -> 16.2 * 0.33 + 14 * 0.34 + 15 * 0.33
        val expected = 16.2 * 0.33 + 14.0 * 0.34 + 15.0 * 0.33
        assertEquals(expected, AapsTddIsf.mixTdd(15.0, 14.0, 3.0, 2.0)!!, 1e-9)
        assertNull(AapsTddIsf.mixTdd(null, 14.0, 3.0, 2.0))
    }

    @Test
    fun oldMixedTddIsNotUsed() {
        AapsTddIsf.storeMixedTdd(20.0, nowMs = 0L)
        assertEquals(20.0, AapsTddIsf.tddForIsf(14.0, nowMs = 60_000L))
        assertEquals(14.0, AapsTddIsf.tddForIsf(14.0, nowMs = 60 * 60_000L))
        AapsTddIsf.storeMixedTdd(null, nowMs = 0L)
        assertEquals(14.0, AapsTddIsf.tddForIsf(14.0, nowMs = 60_000L))
    }
}
