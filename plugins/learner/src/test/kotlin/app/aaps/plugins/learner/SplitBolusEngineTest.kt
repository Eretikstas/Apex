package app.aaps.plugins.learner

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class SplitBolusEngineTest {

    private val min = 60_000L
    private val t0 = 1_000_000 * min
    private val step = 0.05
    private val loopOk = SplitLoopState(lowestPredictionMgdl = 130.0, lowInLast45Min = false)

    private fun normal(total: Double = 2.0) = SplitBolusEngine.plan(t0, MealType.NORMAL, total, step)

    @Test
    fun `the dose takes off only the bolus IOB, a negative basal IOB is never added`() {
        // 30 g at CR 10 = 3.0 U, minus 0.5 U bolus IOB
        assertThat(SplitBolusEngine.dose(30.0, 10.0, 0.5, step)).isWithin(1e-9).of(2.5)
        // a negative bolus IOB (should not happen) is read as 0: no extra insulin
        assertThat(SplitBolusEngine.dose(30.0, 10.0, -0.8, step)).isWithin(1e-9).of(3.0)
        assertThat(SplitBolusEngine.dose(10.0, 10.0, 2.0, step)).isWithin(1e-9).of(0.0)
        assertThat(SplitBolusEngine.dose(30.0, 0.0, 0.0, step)).isWithin(1e-9).of(0.0)
    }

    @Test
    fun `plans give 60 percent now for a normal meal, 50 for slow, all for fast`() {
        assertThat(normal().firstU).isWithin(1e-9).of(1.2)
        assertThat(SplitBolusEngine.plan(t0, MealType.SLOW, 2.0, step).firstU).isWithin(1e-9).of(1.0)
        val fast = SplitBolusEngine.plan(t0, MealType.FAST, 2.0, step)
        assertThat(fast.restU).isWithin(1e-9).of(0.0)
        assertThat(SplitBolusEngine.decide(t0 + 30 * min, fast, 150.0, 20.0, 0.0, loopOk, step)).isEqualTo(SplitDecision.Covered)
    }

    @Test
    fun `the first part is rounded down to the pump step`() {
        assertThat(SplitBolusEngine.plan(t0, MealType.NORMAL, 1.33, step).firstU).isWithin(1e-9).of(0.75)
    }

    @Test
    fun `nothing before 20 minutes`() {
        assertThat(SplitBolusEngine.decide(t0 + 10 * min, normal(), 150.0, 30.0, 0.0, loopOk, step))
            .isEqualTo(SplitDecision.Wait(SplitWait.TOO_EARLY))
    }

    @Test
    fun `a rise of 0_5 in 15 minutes at 7_0 or more gives the rest`() {
        val d = SplitBolusEngine.decide(t0 + 25 * min, normal(), 130.0, 10.0, 0.0, loopOk, step)
        assertThat((d as SplitDecision.Give).units).isWithin(1e-9).of(0.8)
    }

    @Test
    fun `a rise under 7_0 waits (user 13_12, was 5_5)`() {
        assertThat(SplitBolusEngine.decide(t0 + 30 * min, normal(), 120.0, 15.0, 0.0, loopOk, step)).isEqualTo(SplitDecision.Wait(SplitWait.NO_FOOD_SEEN))
        assertThat(SplitBolusEngine.decide(t0 + 30 * min, normal(), 130.0, 5.0, 0.0, loopOk, step)).isEqualTo(SplitDecision.Wait(SplitWait.NO_FOOD_SEEN))
    }

    @Test
    fun `never under 4_5`() {
        assertThat(SplitBolusEngine.decide(t0 + 30 * min, normal(), 79.0, 20.0, 0.0, loopOk, step)).isEqualTo(SplitDecision.Wait(SplitWait.LOW))
        assertThat(SplitBolusEngine.decide(t0 + 30 * min, normal(), null, 20.0, 0.0, loopOk, step)).isEqualTo(SplitDecision.Wait(SplitWait.LOW))
    }

    @Test
    fun `never while falling`() {
        assertThat(SplitBolusEngine.decide(t0 + 30 * min, normal(), 140.0, -3.0, 0.0, loopOk, step)).isEqualTo(SplitDecision.Wait(SplitWait.FALLING))
    }

    @Test
    fun `never within 45 minutes after a low`() {
        val loop = loopOk.copy(lowInLast45Min = true)
        assertThat(SplitBolusEngine.decide(t0 + 30 * min, normal(), 140.0, 20.0, 0.0, loop, step)).isEqualTo(SplitDecision.Wait(SplitWait.AFTER_LOW))
    }

    @Test
    fun `never when the loop predicts under 5_0 or there is no recent loop run`() {
        assertThat(SplitBolusEngine.decide(t0 + 30 * min, normal(), 140.0, 20.0, 0.0, loopOk.copy(lowestPredictionMgdl = 85.0), step))
            .isEqualTo(SplitDecision.Wait(SplitWait.LOOP_PREDICTS_LOW))
        assertThat(SplitBolusEngine.decide(t0 + 30 * min, normal(), 140.0, 20.0, 0.0, loopOk.copy(lowestPredictionMgdl = null), step))
            .isEqualTo(SplitDecision.Wait(SplitWait.NO_LOOP))
        assertThat(SplitBolusEngine.decide(t0 + 30 * min, normal(), 140.0, 20.0, 0.0, loopOk.copy(lowestPredictionMgdl = 90.0), step))
            .isInstanceOf(SplitDecision.Give::class.java)
    }

    @Test
    fun `every other bolus since the meal is taken off the rest`() {
        val d = SplitBolusEngine.decide(t0 + 30 * min, normal(), 140.0, 12.0, 0.3, loopOk, step)
        assertThat((d as SplitDecision.Give).units).isWithin(1e-9).of(0.5)
        assertThat(SplitBolusEngine.decide(t0 + 30 * min, normal(), 140.0, 12.0, 0.8, loopOk, step)).isEqualTo(SplitDecision.Covered)
    }

    @Test
    fun `a bolus by hand counts like an SMB, the first part is left out once`() {
        val plan = normal() // first 1.2 at t0
        val boluses = listOf(
            t0 + 10_000L to 1.2,      // the first part
            t0 + 8 * min to 0.1,      // SMB
            t0 + 15 * min to 0.5,     // a bolus by hand
        )
        assertThat(SplitBolusEngine.otherBoluses(boluses, plan.madeAt, plan.firstU)).isWithin(1e-9).of(0.6)
        // a second bolus of the same size later is not the first part: it counts
        assertThat(SplitBolusEngine.otherBoluses(boluses + (t0 + 20 * min to 1.2), plan.madeAt, plan.firstU)).isWithin(1e-9).of(1.8)
        // the first part not delivered in full does not match: it counts, so the rest gets smaller, never bigger
        assertThat(SplitBolusEngine.otherBoluses(listOf(t0 + 10_000L to 0.9), plan.madeAt, plan.firstU)).isWithin(1e-9).of(0.9)
        // boluses before the meal do not count
        assertThat(SplitBolusEngine.otherBoluses(listOf(t0 - 30 * min to 1.0, t0 to 1.2), plan.madeAt, plan.firstU)).isWithin(1e-9).of(0.0)
    }

    @Test
    fun `not seen by 90 minutes drops the rest, slow meals wait 180`() {
        assertThat(SplitBolusEngine.decide(t0 + 91 * min, normal(), 110.0, 0.0, 0.0, loopOk, step)).isEqualTo(SplitDecision.Dropped)
        val slow = SplitBolusEngine.plan(t0, MealType.SLOW, 2.0, step)
        assertThat(SplitBolusEngine.decide(t0 + 120 * min, slow, 100.0, 1.0, 0.0, loopOk, step)).isEqualTo(SplitDecision.Wait(SplitWait.NO_FOOD_SEEN))
        assertThat(SplitBolusEngine.decide(t0 + 181 * min, slow, 100.0, 1.0, 0.0, loopOk, step)).isEqualTo(SplitDecision.Dropped)
    }

    @Test
    fun `the rest is never over 1 U and never over half of the dose`() {
        // 5 U normal: first 3.0, plan rest 2.0 -> capped to 1.0
        val big = normal(5.0)
        assertThat(big.restU).isWithin(1e-9).of(1.0)
        assertThat(SplitBolusEngine.decide(t0 + 30 * min, big, 150.0, 20.0, 0.0, loopOk, step)).isEqualTo(SplitDecision.Give(1.0))
        // a first share under 50 % would leave more than half: capped to half of the dose
        val low = SplitPlan(t0, MealType.NORMAL, totalU = 1.0, firstU = 0.3)
        assertThat(low.restU).isWithin(1e-9).of(0.5)
    }

    @Test
    fun `the rest goes only a minute after the notice, a stale notice is posted again`() {
        val plan = normal()
        assertThat(SplitBolusEngine.mustWarn(plan, t0 + 30 * min)).isTrue()
        assertThat(SplitBolusEngine.readyToGive(plan, t0 + 30 * min)).isFalse()
        val warned = plan.copy(warnAt = t0 + 30 * min, warnU = 0.8)
        assertThat(SplitBolusEngine.mustWarn(warned, t0 + 30 * min + 30_000L)).isFalse()
        assertThat(SplitBolusEngine.readyToGive(warned, t0 + 30 * min + 30_000L)).isFalse()
        assertThat(SplitBolusEngine.readyToGive(warned, t0 + 31 * min)).isTrue()
        assertThat(SplitBolusEngine.readyToGive(warned, t0 + 36 * min)).isFalse()
        assertThat(SplitBolusEngine.mustWarn(warned, t0 + 36 * min)).isTrue()
    }

    @Test
    fun `a fall under 4_5 within 3 hours after the meal is seen`() {
        assertThat(SplitBolusEngine.fallsAfterMeal(t0 + 60 * min, t0, 75.0, -10.0)).isTrue()
        assertThat(SplitBolusEngine.fallsAfterMeal(t0 + 60 * min, t0, 85.0, -20.0)).isFalse() // not under 4.5
        assertThat(SplitBolusEngine.fallsAfterMeal(t0 + 60 * min, t0, 75.0, -5.0)).isFalse()  // falls slowly
        assertThat(SplitBolusEngine.fallsAfterMeal(t0 + 181 * min, t0, 75.0, -10.0)).isFalse() // too late
        assertThat(SplitBolusEngine.fallsAfterMeal(t0 + 60 * min, t0, null, -10.0)).isFalse()
    }

    // Fast rise rule (user 13.12, own switch, off by default).

    private val rising = 6.0 to 6.0

    @Test
    fun `fast rise gives half of the rest from 10 minutes when the switch is on`() {
        val d = SplitBolusEngine.decide(t0 + 12 * min, normal(), 140.0, 18.0, 0.0, loopOk, step, fastOn = true, steps5Mgdl = rising)
        assertThat(d).isInstanceOf(SplitDecision.GiveEarly::class.java)
        assertThat((d as SplitDecision.GiveEarly).units).isWithin(1e-9).of(0.4)
    }

    @Test
    fun `fast rise does nothing when off, before 10 minutes, twice or on a slow rise`() {
        val wait = SplitDecision.Wait(SplitWait.TOO_EARLY)
        assertThat(SplitBolusEngine.decide(t0 + 12 * min, normal(), 140.0, 18.0, 0.0, loopOk, step, fastOn = false, steps5Mgdl = rising)).isEqualTo(wait)
        assertThat(SplitBolusEngine.decide(t0 + 8 * min, normal(), 140.0, 18.0, 0.0, loopOk, step, fastOn = true, steps5Mgdl = rising)).isEqualTo(wait)
        assertThat(SplitBolusEngine.decide(t0 + 12 * min, normal().copy(earlyU = 0.4), 140.0, 18.0, 0.4, loopOk, step, fastOn = true, steps5Mgdl = rising)).isEqualTo(wait)
        assertThat(SplitBolusEngine.decide(t0 + 12 * min, normal(), 140.0, 18.0, 0.0, loopOk, step, fastOn = true, steps5Mgdl = 6.0 to 3.0)).isEqualTo(wait)
        assertThat(SplitBolusEngine.decide(t0 + 12 * min, normal(), 120.0, 18.0, 0.0, loopOk, step, fastOn = true, steps5Mgdl = rising)).isEqualTo(wait)
        assertThat(SplitBolusEngine.decide(t0 + 12 * min, normal(), 140.0, 18.0, 0.0, loopOk, step, fastOn = true, steps5Mgdl = null)).isEqualTo(wait)
    }

    @Test
    fun `fast rise keeps every guard`() {
        val low = SplitLoopState(lowestPredictionMgdl = 80.0, lowInLast45Min = false)
        assertThat(SplitBolusEngine.decide(t0 + 12 * min, normal(), 140.0, 18.0, 0.0, low, step, fastOn = true, steps5Mgdl = rising))
            .isEqualTo(SplitDecision.Wait(SplitWait.LOOP_PREDICTS_LOW))
        val afterLow = SplitLoopState(lowestPredictionMgdl = 130.0, lowInLast45Min = true)
        assertThat(SplitBolusEngine.decide(t0 + 12 * min, normal(), 140.0, 18.0, 0.0, afterLow, step, fastOn = true, steps5Mgdl = rising))
            .isEqualTo(SplitDecision.Wait(SplitWait.AFTER_LOW))
        // SMB since the meal comes off first: 0.8 - 0.6 = 0.2, half 0.1.
        val d = SplitBolusEngine.decide(t0 + 12 * min, normal(), 140.0, 18.0, 0.6, loopOk, step, fastOn = true, steps5Mgdl = rising)
        assertThat((d as SplitDecision.GiveEarly).units).isWithin(1e-9).of(0.1)
    }

    @Test
    fun `after the early half the usual rule gives only the remainder`() {
        val plan = normal().copy(earlyU = 0.4)
        val d = SplitBolusEngine.decide(t0 + 25 * min, plan, 140.0, 18.0, 0.4, loopOk, step, fastOn = true, steps5Mgdl = rising)
        assertThat((d as SplitDecision.Give).units).isWithin(1e-9).of(0.4)
    }

    @Test
    fun `the early half counts even before it is in the history`() {
        // Early 0.4 given, the history does not show it yet: only 0.4 more, not 0.8.
        val d = SplitBolusEngine.decide(t0 + 25 * min, normal().copy(earlyU = 0.4), 140.0, 18.0, 0.0, loopOk, step, fastOn = true, steps5Mgdl = rising)
        assertThat((d as SplitDecision.Give).units).isWithin(1e-9).of(0.4)
        // SMB on top of it in the history: the bigger one counts.
        val more = SplitBolusEngine.decide(t0 + 25 * min, normal().copy(earlyU = 0.4), 140.0, 18.0, 0.6, loopOk, step, fastOn = true, steps5Mgdl = rising)
        assertThat((more as SplitDecision.Give).units).isWithin(1e-9).of(0.2)
    }
}
