package app.aaps.core.objects.learner

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LearnerAuditorFactorsTest {

    private val now = 10_000_000L

    @Test
    fun `doses are neutral when the auditor is off or the answer is old`() {
        assertTrue(LearnerAuditorFactors.doses(false, 0.5, 0.5, now, now).neutral)
        assertTrue(LearnerAuditorFactors.doses(true, 0.5, 0.5, now - LearnerAuditorFactors.MAX_AGE_MS - 1, now).neutral)
        assertTrue(LearnerAuditorFactors.doses(true, 0.5, 0.5, 0L, now).neutral)
        // Written in the future (clock change): not used.
        assertTrue(LearnerAuditorFactors.doses(true, 0.5, 0.5, now + 60_000L, now).neutral)
    }

    @Test
    fun `doses can only go down`() {
        val d = LearnerAuditorFactors.doses(true, 1.4, 2.0, now, now)
        assertEquals(1.0, d.smb)
        assertEquals(1.0, d.tbr)
        val low = LearnerAuditorFactors.doses(true, 0.3, 0.8, now - 60_000L, now)
        assertEquals(0.3, low.smb)
        assertEquals(0.8, low.tbr)
        val bad = LearnerAuditorFactors.doses(true, Double.NaN, -1.0, now, now)
        assertEquals(1.0, bad.smb)
        assertEquals(0.0, bad.tbr)
    }

    private fun isf(factor: Double, bg: Double = 180.0, delta: Double = 3.0, shortAvg: Double = 2.0, calm: Boolean = false, allowed: Boolean = true) =
        LearnerAuditorFactors.isf(
            enabled = true, allowed = allowed, factor = factor, writtenAt = now, now = now,
            bgMgdl = bg, deltaMgdl = delta, shortAvgDeltaMgdl = shortAvg, calm = calm,
        )

    @Test
    fun `isf factor needs the user's switch`() {
        assertEquals(1.0, isf(0.9, allowed = false))
        assertEquals(1.0, isf(1.1, allowed = false))
    }

    @Test
    fun `less insulin is always allowed and bounded`() {
        assertEquals(1.1, isf(1.1, bg = 80.0, delta = -5.0, calm = true))
        assertEquals(LearnerAuditorFactors.ISF_FACTOR_MAX, isf(2.0))
    }

    @Test
    fun `more insulin is refused when low, falling or calm`() {
        assertEquals(0.9, isf(0.9))
        assertEquals(LearnerAuditorFactors.ISF_FACTOR_MIN, isf(0.5))
        assertEquals(1.0, isf(0.9, bg = 110.0))
        assertEquals(1.0, isf(0.9, delta = -1.0))
        assertEquals(1.0, isf(0.9, shortAvg = -0.5))
        assertEquals(1.0, isf(0.9, calm = true))
    }
}
