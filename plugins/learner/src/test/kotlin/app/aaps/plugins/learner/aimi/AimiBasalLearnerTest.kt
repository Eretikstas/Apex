package app.aaps.plugins.learner.aimi

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/** The AIMI basal learner as copied: these numbers are what AIMI itself does with the same input. */
class AimiBasalLearnerTest {

    private val step = 300_000L

    private fun run(learner: AimiBasalLearner, steps: Int, bg: Double, delta: Double, fasting: Boolean = false, every: (Int, Long) -> Unit = { _, _ -> }) {
        var t = 0L
        repeat(steps) {
            learner.process(t, bg, delta, 15.0, 15.0, fasting)
            every(it, t)
            t += step
        }
    }

    @Test
    fun `flat glucose keeps 1_0`() {
        val l = AimiBasalLearner()
        run(l, 288, 110.0, 0.0, fasting = true)
        assertThat(l.getMultiplier()).isWithin(1e-9).of(1.0)
    }

    @Test
    fun `lows with hypo events bring it down, never under 0_70`() {
        val l = AimiBasalLearner()
        run(l, 576, 75.0, -1.5, fasting = true) { i, t -> if (i % 6 == 0) l.onHypoDetected(t) }
        assertThat(l.getMultiplier()).isLessThan(0.95)
        assertThat(l.getMultiplier()).isAtLeast(AimiBasalLearner.CLAMP_MIN)
    }

    /**
     * Our fix: in AIMI the pull back to 1.0 (0.02) was bigger than each step up, so a steady rise never raised it.
     * Now the pull back works only when the update saw no trend.
     */
    @Test
    fun `a steady rise raises it, a steady fall lowers it`() {
        val up = AimiBasalLearner()
        run(up, 288, 160.0, 2.0)
        assertThat(up.shortTermMultiplier).isGreaterThan(1.05)
        assertThat(up.mediumTermMultiplier).isGreaterThan(1.0)
        assertThat(up.getMultiplier()).isGreaterThan(1.03)
        assertThat(up.getMultiplier()).isAtMost(AimiBasalLearner.CLAMP_MAX)

        val down = AimiBasalLearner()
        run(down, 288, 110.0, -2.0)
        assertThat(down.shortTermMultiplier).isLessThan(0.95)
        assertThat(down.getMultiplier()).isLessThan(0.97)
    }

    @Test
    fun `calm glucose after a rise brings it back to 1_0`() {
        val l = AimiBasalLearner()
        run(l, 72, 160.0, 2.0)
        val raised = l.shortTermMultiplier
        assertThat(raised).isGreaterThan(1.0)
        var t = 72 * step
        repeat(288) {
            l.process(t, 110.0, 0.0, 15.0, 15.0, false)
            t += step
        }
        assertThat(l.shortTermMultiplier).isWithin(1e-9).of(1.0)
    }

    @Test
    fun `a persistent high raises the short term`() {
        val l = AimiBasalLearner()
        l.onPersistentHyper(10 * 3_600_000L)
        assertThat(l.shortTermMultiplier).isWithin(1e-9).of(1.10)
    }

    @Test
    fun `no rise is learned in the 3 h after a hypo`() {
        val l = AimiBasalLearner()
        l.onHypoDetected(0L)
        val afterHypo = l.shortTermMultiplier
        l.onPersistentHyper(60 * 60_000L)
        assertThat(l.shortTermMultiplier).isEqualTo(afterHypo)
    }
}
