package app.aaps.plugins.learner

import app.aaps.plugins.learner.pkpd.ExponentialKernel
import app.aaps.plugins.learner.pkpd.PkPdParams
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/** The AIMI real ISF meter and the AIMI advisor hints, on made-up 5 minute histories. */
class ObservedIsfAndHintsTest {

    private fun step(k: Int, bg: Double, insulin: Double = 0.025, bolus: Double = 0.0, meal: Double = 0.0) =
        LearnerStep(k * 300_000L, (k / 12) % 24, (k % 12) * 5, bg, insulin, meal, 0.0, 30.0, 0.0, bolus)

    /** 7 days, basal 0.3 U/h, a 2 U correction every 6 h, a body ISF of 100 mg/dL per U, a slow rise between doses. */
    private fun week(meal: Boolean): List<LearnerStep> {
        val n = 288 * 7
        val insulin = DoubleArray(n) { 0.3 / 12 }
        for (k in 0 until n step 72) insulin[k] += 2.0
        val kernel = ExponentialKernel()
        val curve = PkPdParams(diaHrs = 6.0, peakMin = 60.0)
        var level = 200.0
        return (0 until n).map { k ->
            var used = 0.0
            for (j in 0 until minOf(k + 1, 72)) used += (insulin[k - j] - 0.3 / 12) * (kernel.iobResidual(j * 5.0, curve) - kernel.iobResidual(j * 5.0 + 5.0, curve))
            level += -100.0 * used + if (k % 72 >= 36) 200.0 / 36 else 0.0
            step(k, level, insulin[k], if (k % 72 == 0) 2.0 else 0.0, if (meal && k % 72 == 0) 20.0 else 0.0)
        }
    }

    @Test
    fun `clean falls show the body ISF`() {
        val isf = ObservedIsfEngine.card(week(meal = false), DoubleArray(24) { 0.3 }, 90.0, 60.0, 6.0)
        assertThat(isf.windows).isAtLeast(3)
        assertThat(isf.medianMgdl!!).isWithin(25.0).of(100.0)
    }

    @Test
    fun `carbs stop every window`() {
        assertThat(ObservedIsfEngine.card(week(meal = true), DoubleArray(24) { 0.3 }, 90.0, 60.0, 6.0).windows).isEqualTo(0)
    }

    @Test
    fun `the four AIMI hints`() {
        val lows = LearnerHintsEngine.hints((0 until 576).map { step(it, if (it % 10 == 0) 60.0 else 120.0) })
        assertThat(lows.map { it.kind }).containsExactly(LearnerHintKind.MANY_LOWS, LearnerHintKind.BASAL_HEAVY)
        assertThat(lows.first().pct).isEqualTo(10)
        val highs = LearnerHintsEngine.hints((0 until 576).map { step(it, if (it % 4 == 0) 220.0 else 120.0, if (it % 12 == 0) 0.5 else 0.025, if (it % 12 == 0) 0.475 else 0.0) })
        assertThat(highs.map { it.kind }).containsExactly(LearnerHintKind.MANY_HIGHS)
        assertThat(LearnerHintsEngine.hints((0 until 100).map { step(it, 60.0) })).isEmpty()
    }

    // ISF self-check (user 12.12).

    @Test
    fun `falls while the loop used another ISF are left out`() {
        val steps = week(meal = false)
        val plain = ObservedIsfEngine.card(steps, DoubleArray(24) { 0.3 }, 90.0, 60.0, 6.0)
        // The loop ran on 90 x 1.3 (AutoISF made the ISF weaker) all the time: no fall counts.
        val runs = steps.map { ApsRun(it.time, "", variableSensMgdl = 90.0 * 1.3) }
        val autoIsf = ObservedIsfEngine.card(steps, DoubleArray(24) { 0.3 }, 90.0, 60.0, 6.0, runs)
        assertThat(autoIsf.windows).isEqualTo(0)
        assertThat(autoIsf.excludedAutoIsf).isEqualTo(plain.windows)
        // On the profile ISF (within 5 %) every fall counts.
        val same = ObservedIsfEngine.card(steps, DoubleArray(24) { 0.3 }, 90.0, 60.0, 6.0, steps.map { ApsRun(it.time, "", variableSensMgdl = 92.0) })
        assertThat(same.windows).isEqualTo(plain.windows)
    }

    @Test
    fun `each fall is compared with the profile ISF in effect then`() {
        val steps = week(meal = false).map { it.copy(isfMgdl = 50.0, profileBasalU = 0.3) }
        val isf = ObservedIsfEngine.card(steps, DoubleArray(24) { 0.3 }, 90.0, 60.0, 6.0)
        // Real about 100 against 50 in effect then: about twice the profile ISF.
        assertThat(isf.ratio!!).isWithin(0.5).of(2.0)
        assertThat(isf.check.profileChanged).isFalse()
    }

    @Test
    fun `each dose decays with the insulin curve in effect then, not with today's`() {
        val plain = ObservedIsfEngine.card(week(meal = false), DoubleArray(24) { 0.3 }, 90.0, 60.0, 6.0)
        // The week ran on peak 60 min / DIA 6 h; today's profile has peak 90 min / DIA 4 h.
        val history = week(meal = false).map { it.copy(isfMgdl = 90.0, profileBasalU = 0.3, peakMin = 60.0, diaH = 6.0) }
        val isf = ObservedIsfEngine.card(history, DoubleArray(24) { 0.3 }, 90.0, 90.0, 4.0)
        assertThat(isf.windows).isEqualTo(plain.windows)
        assertThat(isf.medianMgdl!!).isWithin(0.5).of(plain.medianMgdl!!)
        // Without the history the curve of today is used, and the result moves.
        val today = ObservedIsfEngine.card(week(meal = false), DoubleArray(24) { 0.3 }, 90.0, 90.0, 4.0)
        assertThat(today.medianMgdl == plain.medianMgdl && today.windows == plain.windows).isFalse()
    }

    @Test
    fun `falls near steps of unknown profile are left out, not filled with today's profile`() {
        val known = week(meal = false).map { it.copy(isfMgdl = 90.0, profileBasalU = 0.3) }
        val all = ObservedIsfEngine.card(known, DoubleArray(24) { 0.3 }, 90.0, 60.0, 6.0)
        // The profile of day 3 is not known.
        val gap = known.mapIndexed { k, s -> if (k / 288 == 3) s.copy(isfMgdl = null, profileBasalU = null) else s }
        val isf = ObservedIsfEngine.card(gap, DoubleArray(24) { 0.3 }, 90.0, 60.0, 6.0)
        assertThat(isf.excludedNoProfile).isGreaterThan(0)
        assertThat(isf.windows).isLessThan(all.windows)
        assertThat(all.excludedNoProfile).isEqualTo(0)
    }

    private fun fall(i: Int, ratio: Double) = IsfWindow(i * 3_600_000L, 90.0 * ratio, 90.0, 1.0, 90.0 * ratio, night = false)

    @Test
    fun `the ISF check confirms a steady result and flags a drift`() {
        val steady = ObservedIsfEngine.check(List(8) { fall(it, 1.2) })
        assertThat(steady.confirmed).isTrue()
        assertThat(steady.confidence).isEqualTo(Confidence.HIGH)
        val drift = ObservedIsfEngine.check(List(3) { fall(it, 1.2) } + List(3) { fall(it + 3, 0.8) })
        assertThat(drift.drift).isTrue()
        assertThat(drift.confirmed).isFalse()
        assertThat(ObservedIsfEngine.check(List(3) { fall(it, 1.2) }).confirmed).isNull()
    }
}
