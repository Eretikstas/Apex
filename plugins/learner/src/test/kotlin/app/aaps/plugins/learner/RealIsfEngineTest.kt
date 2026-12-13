package app.aaps.plugins.learner

import app.aaps.plugins.learner.pkpd.ExponentialKernel
import app.aaps.plugins.learner.pkpd.PkPdParams
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/** The real ISF card on made-up 5 minute histories: a body ISF of 100 mg/dL per U, basal 0.3 U/h. */
class RealIsfEngineTest {

    private val basal = DoubleArray(24) { 0.3 }

    /**
     * [days] days. Every 12 h glucose jumps up by 200 (no carbs entered) and 2 U go in. Glucose moves by the insulin
     * used up (ISF 100) plus [drift] mg/dL each 5 min. [mealAt] puts carbs on each dose.
     */
    private fun history(days: Int, drift: Double = 0.0, meal: Boolean = false): List<LearnerStep> {
        val n = 288 * days
        val insulin = DoubleArray(n) { 0.3 / 12 }
        for (k in 0 until n step 144) insulin[k] += 2.0
        val kernel = ExponentialKernel()
        val curve = PkPdParams(diaHrs = 6.0, peakMin = 60.0)
        var level = 100.0
        return (0 until n).map { k ->
            var used = 0.0
            for (j in 0 until minOf(k + 1, 73)) used += (insulin[k - j] - 0.3 / 12) * (kernel.iobResidual(j * 5.0, curve) - kernel.iobResidual(j * 5.0 + 5.0, curve))
            if (k % 144 == 0) level += 200.0
            level += -100.0 * used + drift
            LearnerStep(k * 300_000L, (k / 12) % 24, (k % 12) * 5, level, insulin[k], if (meal && k % 144 == 0) 40.0 else 0.0, 0.0, 30.0)
        }
    }

    private fun runs(steps: List<LearnerStep>, isf: Double, bgIsf: Double? = null) =
        steps.map { IsfRun(it.time, isf, bgIsf = bgIsf, acceIsf = 1.0, ppIsf = 1.0, duraIsf = 1.0) }

    @Test
    fun `drift shows in quiet steps`() {
        val card = RealIsfEngine.card(history(30, drift = 0.5), emptyList(), basal, 100.0, 60.0, 6.0)
        val reliable = card.drift.filter { it.mgdlPer5 != null }
        assertThat(reliable).isNotEmpty()
        reliable.forEach {
            assertThat(it.mgdlPer5!!).isWithin(0.1).of(0.5)
            assertThat(it.reliable).isTrue()
        }
    }

    @Test
    fun `no drift reads as zero`() {
        val card = RealIsfEngine.card(history(30), emptyList(), basal, 100.0, 60.0, 6.0)
        card.drift.mapNotNull { it.mgdlPer5 }.forEach { assertThat(it).isWithin(0.05).of(0.0) }
    }

    @Test
    fun `real ISF against the ISF the loop used`() {
        val steps = history(30)
        // The loop used 125 while the body ISF is 100: the real one is 80 % of it.
        val card = RealIsfEngine.card(steps, runs(steps, 125.0), basal, 100.0, 60.0, 6.0)
        assertThat(card.falls).isAtLeast(50)
        assertThat(card.all.ratio!!).isWithin(0.1).of(0.8)
        assertThat(card.all.enough).isTrue()
    }

    @Test
    fun `the drift is taken off the falls`() {
        val steps = history(30, drift = 0.5)
        val card = RealIsfEngine.card(steps, runs(steps, 100.0), basal, 100.0, 60.0, 6.0)
        // Falls happen at hours 0 and 12; the drift there is known only when that part has quiet steps too.
        val corrected = card.parts.filter { (p, g) -> g.falls > 0 && card.drift.first { it.part == p }.mgdlPer5 != null }
        corrected.values.forEach { assertThat(it.ratio!!).isWithin(0.1).of(1.0) }
    }

    @Test
    fun `carbs stop every fall`() {
        val steps = history(30, meal = true)
        assertThat(RealIsfEngine.card(steps, runs(steps, 100.0), basal, 100.0, 60.0, 6.0).falls).isEqualTo(0)
    }

    @Test
    fun `falls are grouped by the strongest AutoISF factor`() {
        val steps = history(30)
        val card = RealIsfEngine.card(steps, runs(steps, 125.0, bgIsf = 1.25), basal, 100.0, 60.0, 6.0)
        assertThat(card.factors.getValue(IsfFactor.BG).falls).isEqualTo(card.falls)
        val near = RealIsfEngine.card(steps, runs(steps, 100.0, bgIsf = 1.01), basal, 100.0, 60.0, 6.0)
        assertThat(near.factors.getValue(IsfFactor.NONE).falls).isEqualTo(near.falls)
        assertThat(RealIsfEngine.factor(emptyList())).isNull()
    }

    @Test
    fun `forward check trusts a steady ratio`() {
        val steps = history(30)
        val fw = RealIsfEngine.card(steps, runs(steps, 125.0), basal, 100.0, 60.0, 6.0).forward!!
        assertThat(fw.checked).isAtLeast(RealIsfEngine.FORWARD_MIN_CHECKED)
        assertThat(fw.errPartMgdl).isLessThan(fw.errAsIsMgdl)
        assertThat(fw.trusted).isTrue()
    }

    @Test
    fun `forward check does not trust when AutoISF was right`() {
        val steps = history(30)
        val fw = RealIsfEngine.card(steps, runs(steps, 100.0), basal, 100.0, 60.0, 6.0).forward!!
        assertThat(fw.trusted).isFalse()
    }

    @Test
    fun `a few falls are not enough`() {
        val fall = RealIsfFall(0L, 60, 100.0, 1.0, 100.0, 80.0, IsfPart.DAY, null, 1.0)
        val g = RealIsfEngine.group(List(3) { fall })
        assertThat(g.falls).isEqualTo(3)
        assertThat(g.ratio!!).isWithin(0.001).of(0.8)
        assertThat(g.enough).isFalse()
        assertThat(RealIsfEngine.group(emptyList()).ratio).isNull()
    }

    // Drift against the basal card.

    private fun drifts(mgdlPer5: Double, reliable: Boolean = true) = IsfPart.entries.map { IsfDrift(it, 100, mgdlPer5, mgdlPer5, mgdlPer5, reliable) }

    private fun hours(needFactor: Double) = (0 until 24).map { HourResult(it, 0.3, 0.3 * needFactor, HourSource.MEASURED, 3) }

    @Test
    fun `drift and basal card agree or disagree`() {
        // +1 mg/dL per 5 min = 12 per hour; ISF 100 -> 0.12 U/h = +40 % of 0.3 U/h.
        val more = RealIsfEngine.basalCheck(drifts(1.0), hours(1.3), basal, 100.0)
        assertThat(more.first().driftUph!!).isWithin(1e-9).of(0.12)
        assertThat(more.first().driftPct!!).isWithin(1e-6).of(40.0)
        assertThat(more.first().cardPct!!).isWithin(1e-6).of(30.0)
        assertThat(more.map { it.verdict }.toSet()).containsExactly(BasalVerdict.BOTH_MORE)
        assertThat(RealIsfEngine.basalCheck(drifts(-1.0), hours(0.7), basal, 100.0).first().verdict).isEqualTo(BasalVerdict.BOTH_LESS)
        assertThat(RealIsfEngine.basalCheck(drifts(1.0), hours(0.7), basal, 100.0).first().verdict).isEqualTo(BasalVerdict.DISAGREE)
        assertThat(RealIsfEngine.basalCheck(drifts(1.0), hours(1.0), basal, 100.0).first().verdict).isEqualTo(BasalVerdict.DRIFT_ONLY)
        assertThat(RealIsfEngine.basalCheck(drifts(0.0), hours(1.3), basal, 100.0).first().verdict).isEqualTo(BasalVerdict.CARD_ONLY)
        assertThat(RealIsfEngine.basalCheck(drifts(0.0), hours(1.0), basal, 100.0).first().verdict).isEqualTo(BasalVerdict.BOTH_OK)
        // A drift that is not sure does not count.
        assertThat(RealIsfEngine.basalCheck(drifts(1.0, reliable = false), hours(0.7), basal, 100.0).first().verdict).isEqualTo(BasalVerdict.CARD_ONLY)
        val none = (0 until 24).map { HourResult(it, 0.3, null, HourSource.NONE, 0) }
        assertThat(RealIsfEngine.basalCheck(drifts(1.0, reliable = false), none, basal, 100.0).first().verdict).isEqualTo(BasalVerdict.NO_DATA)
    }
}
