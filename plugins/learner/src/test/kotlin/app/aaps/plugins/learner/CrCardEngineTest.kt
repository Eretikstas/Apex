package app.aaps.plugins.learner

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/** The CR card, on made-up days: basal 0.3 U/h exactly as the profile, meals at 07, 13 and 19 h. */
class CrCardEngineTest {

    private val isf = 50.0
    private val basal = DoubleArray(24) { 0.3 }

    /** [days] days from 00:00, 110 mg/dL, the profile basal. [edit] changes a step by its index. */
    private fun days(days: Int, edit: (Int, LearnerStep) -> LearnerStep = { _, s -> s }): List<LearnerStep> =
        List(days * 288) { k -> edit(k, LearnerStep(k * 300_000L, (k / 12) % 24, (k % 12) * 5, 110.0, 0.025, 0.0, 0.0, 30.0)) }

    private fun mealAt(k: Int, hour: Int) = k % 288 == hour * 12

    /** A meal of [carbs] g with a bolus of [bolus] U at 07, 13 and 19 h. */
    private fun meals(carbs: Double, bolus: Double): (Int, LearnerStep) -> LearnerStep = { k, s ->
        if (mealAt(k, 7) || mealAt(k, 13) || mealAt(k, 19)) s.copy(mealG = carbs, bolusU = bolus, insulinU = s.insulinU + bolus) else s
    }

    @Test
    fun `real CR is carbs over the insulin above the basal`() {
        val card = CrCardEngine.card(days(5, meals(30.0, 1.5)), basal, DoubleArray(24) { 20.0 }, isf)
        assertThat(card.used).isEqualTo(15)
        card.groups.filter { it.meals > 0 }.forEach { assertThat(it.realCr!!).isWithin(1e-6).of(20.0) }
        assertThat(card.proposal).isNull()
    }

    @Test
    fun `a CR too big gets 10 percent smaller, a CR too small 10 percent bigger`() {
        val tooBig = CrCardEngine.card(days(5, meals(30.0, 1.5)), basal, DoubleArray(24) { 25.0 }, isf)
        assertThat(tooBig.groups.filter { it.meals > 0 }.all { it.factor == 0.9 }).isTrue()
        assertThat(CrCardEngine.changes(CrSlot.MORNING, DoubleArray(24) { 25.0 }, 0.9).map { it.to }).containsExactly(22.5, 22.5, 22.5, 22.5, 22.5)
        val tooSmall = CrCardEngine.card(days(5, meals(30.0, 1.0)), basal, DoubleArray(24) { 20.0 }, isf)
        assertThat(tooSmall.groups.filter { it.meals > 0 }.all { it.factor == 1.1 }).isTrue()
    }

    @Test
    fun `no stronger CR when meals often end in a low`() {
        // Every evening meal ends low (60 mg/dL two hours after): a smaller CR is never proposed there.
        val steps = days(5) { k, s ->
            val m = meals(30.0, 1.5)(k, s)
            if (k % 288 == 21 * 12) m.copy(bgMgdl = 60.0) else m
        }
        val evening = CrCardEngine.card(steps, basal, DoubleArray(24) { 25.0 }, isf).groups.single { it.slot == CrSlot.EVENING }
        assertThat(evening.lowMeals).isEqualTo(evening.meals)
        assertThat(evening.factor).isEqualTo(1.0)
        assertThat(CrCardEngine.factor(meals = 5, lows = 1, realCr = 20.0, usedCr = 25.0)).isEqualTo(1.0)
        assertThat(CrCardEngine.factor(meals = 6, lows = 1, realCr = 20.0, usedCr = 25.0)).isEqualTo(0.9)
    }

    @Test
    fun `hypo carbs after the meal count as eaten`() {
        val steps = days(2) { k, s ->
            val m = meals(30.0, 1.5)(k, s)
            if (k == 288 + 13 * 12 + 30) m.copy(hypoG = 6.0, bgMgdl = 65.0) else m
        }
        val skipped = HashMap<CrSkip, Int>()
        val meal = CrCardEngine.meals(steps, basal, isf, skipped).single { it.index == 288 + 13 * 12 }
        assertThat(meal.realCr).isWithin(1e-6).of(36.0 / 1.5)
        assertThat(meal.lowAfter).isTrue()
    }

    @Test
    fun `glucose higher at the end means more insulin was needed`() {
        val start = 288 + 13 * 12
        val steps = days(2) { k, s ->
            val m = meals(30.0, 1.5)(k, s)
            if (k in start + 45 until start + 48) m.copy(bgMgdl = 160.0) else m
        }
        val meal = CrCardEngine.meals(steps, basal, isf, HashMap()).single { it.index == start }
        // 1.5 U + (160 - 110) / 50 = 2.5 U for 30 g
        assertThat(meal.realCr).isWithin(1e-6).of(12.0)
    }

    @Test
    fun `the quality filter drops rebounds, meals without a bolus and meals close together`() {
        val day2 = 288
        val steps = days(2) { k, s ->
            when (k) {
                day2 + 7 * 12      -> s.copy(mealG = 30.0, bolusU = 1.5, insulinU = s.insulinU + 1.5)
                day2 + 7 * 12 - 10 -> s.copy(bgMgdl = 60.0)                    // a low 50 min before
                day2 + 13 * 12     -> s.copy(mealG = 30.0)                     // no bolus
                day2 + 19 * 12     -> s.copy(mealG = 30.0, bolusU = 1.5, insulinU = s.insulinU + 1.5)
                day2 + 20 * 12     -> s.copy(mealG = 15.0, bolusU = 0.7, insulinU = s.insulinU + 0.7)
                day2 + 2 * 12      -> s.copy(mealG = 5.0)                      // under 10 g
                else               -> s
            }
        }
        val skipped = HashMap<CrSkip, Int>()
        assertThat(CrCardEngine.meals(steps, basal, isf, skipped)).isEmpty()
        assertThat(skipped[CrSkip.AFTER_LOW]).isEqualTo(1)
        assertThat(skipped[CrSkip.NO_BOLUS]).isEqualTo(1)
        assertThat(skipped[CrSkip.OVERLAP]).isEqualTo(2)
        assertThat(skipped[CrSkip.SMALL]).isEqualTo(1)
    }

    @Test
    fun `an old cannula is not used`() {
        val steps = days(2, meals(30.0, 1.5)).map { it.copy(cannulaAgeH = 80.0) }
        val skipped = HashMap<CrSkip, Int>()
        assertThat(CrCardEngine.meals(steps, basal, isf, skipped)).isEmpty()
        assertThat(skipped[CrSkip.CANNULA]).isEqualTo(6)
    }

    // Self-check (user 12.12).

    private fun meal(i: Int, ratio: Double) = CrCardEngine.Meal(i, 13, 30.0, 25.0 * ratio, false, usedCr = 25.0, needU = 30.0 / (25.0 * ratio), eatenG = 30.0)

    @Test
    fun `the same result on the older and the newer meals is confirmed`() {
        val check = CrCardEngine.check(List(6) { meal(it, 0.8) })
        assertThat(check.confirmed).isTrue()
        assertThat(check.drift).isFalse()
        assertThat(check.confidence).isEqualTo(Confidence.MEDIUM)
        assertThat(check.errLearnedU).isLessThan(check.errUsedU)
        assertThat(CrCardEngine.check(List(8) { meal(it, 0.8) }).confidence).isEqualTo(Confidence.HIGH)
    }

    @Test
    fun `a result the newer meals do not support is not confirmed`() {
        val check = CrCardEngine.check(List(3) { meal(it, 1.2) } + List(3) { meal(it + 3, 0.85) })
        assertThat(check.confirmed).isFalse()
        assertThat(check.drift).isTrue()
    }

    @Test
    fun `too few meals give low confidence and no verdict`() {
        val check = CrCardEngine.check(List(3) { meal(it, 0.8) })
        assertThat(check.confirmed).isNull()
        assertThat(check.confidence).isEqualTo(Confidence.LOW)
    }

    @Test
    fun `each meal is compared with the profile CR in effect then`() {
        // Real CR 20 g/U all the time. Days 0-2 ran with CR 30, days 3-5 with CR 20 (the CR of today): the profile
        // was already fixed. Today's profile alone would say "fine"; the old meals say "much too big". The learner
        // sees the change (drift) and proposes nothing until the new CR is judged on its own.
        val steps = days(6) { k, s -> meals(30.0, 1.5)(k, s).copy(icG = if (k < 3 * 288) 30.0 else 20.0, isfMgdl = isf, profileBasalU = 0.3) }
        val card = CrCardEngine.card(steps, basal, DoubleArray(24) { 20.0 }, isf)
        card.groups.filter { it.meals > 0 }.forEach {
            assertThat(it.check.profileChanged).isTrue()
            assertThat(it.check.drift).isTrue()
            assertThat(it.factor).isEqualTo(1.0)
        }
    }

    @Test
    fun `the basal and ISF in effect then are used for the insulin needed`() {
        // The basal in effect was 0.6 U/h, not today's 0.3: the extra insulin above it is the bolus only.
        val steps = days(2) { k, s -> meals(30.0, 1.5)(k, s).let { m -> m.copy(insulinU = m.insulinU + 0.025, profileBasalU = 0.6, icG = 20.0, isfMgdl = isf) } }
        val meal = CrCardEngine.meals(steps, basal, isf, HashMap()).single { it.index == 288 + 13 * 12 }
        assertThat(meal.realCr).isWithin(1e-6).of(20.0)
    }

    @Test
    fun `with profile history a meal of unknown profile is skipped, not filled with today's profile`() {
        // Day 1 has no profile history: its 3 meals are skipped; day 0 is used as known.
        val steps = days(2) { k, s ->
            val m = meals(30.0, 1.5)(k, s)
            if (k >= 288) m else m.copy(icG = 20.0, isfMgdl = isf, profileBasalU = 0.3)
        }
        val skipped = HashMap<CrSkip, Int>()
        val meals = CrCardEngine.meals(steps, basal, isf, skipped, DoubleArray(24) { 20.0 })
        assertThat(meals.map { it.index / 288 }.toSet()).containsExactly(0)
        assertThat(skipped[CrSkip.NO_PROFILE]).isEqualTo(3)
    }
}
