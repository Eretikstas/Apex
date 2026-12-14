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
}
