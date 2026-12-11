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
     * A finding about AIMI, kept as a test so a change shows: a slow steady rise does NOT raise it. Each step up
     * (+1.25 % short, +1.8 % medium after the averaging) is smaller than the pull back to 1.0 (0.02), so it stays at 1.0.
     * Only the persistent-high event raises it.
     */
    @Test
    fun `a steady rise alone does not raise it, a persistent high does`() {
        val l = AimiBasalLearner()
        run(l, 576, 160.0, 2.0)
        assertThat(l.getMultiplier()).isWithin(1e-9).of(1.0)
        l.onPersistentHyper(576 * step)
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
